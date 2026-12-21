package com.abstreamace.kidchoice

import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.content.Intent

/**
 * 「一口氣唸完全部選項、用停頓分隔」的語音辨識器。
 *
 * 與設定畫面原本每格的單個語音輸入（[MainActivity.startVoiceInput]，走 RecognizerIntent
 * launcher）不同：此處直接用 [SpeechRecognizer] 持續辨識，並**自行偵測停頓**來切分選項。
 *
 * ## 為什麼自己偵測停頓
 * Google 的辨識結果（不論 launcher 或 SpeechRecognizer 的最終 onResults）只給一段合併文字，
 * 不帶逐詞時間戳／停頓資訊，無法從結果字串看出斷點。故改用「持續監聽 partial 結果，
 * 當辨識文字一段時間（[silenceMs]）沒有再增長 → 視為一個停頓」來切段，不依賴引擎是否提供
 * word timing（各機型／引擎支援不一，不可靠）。
 *
 * ## 切段邏輯
 * - 監聽 [onPartialResults]：每次 partial 文字比上次長，就更新「最後增長時間」並排程一個
 *   [silenceMs] 後的檢查。
 * - 檢查時若文字自上次起未再增長，且累積了新內容 → 把「上次切點之後的新增片段」當成一個選項
 *   送出（[onSegment]），並記下新切點。
 * - [onResults]（最終）：收尾把最後一段送出，然後 [onDone]。
 * - 單段模式（[splitOnPause] = false）：不中途切段，等最終 [onResults] 整段一句回。
 *
 * 注意：本類別所有回呼都在主執行緒觸發（SpeechRecognizer 的 listener 即在主緒）。
 * 呼叫端負責執行期 RECORD_AUDIO 權限與生命週期（用完呼叫 [destroy]）。
 */
class BulkVoiceRecognizer(
	private val context: Context,
	/** 停頓門檻：辨識文字停止增長超過這段時間（毫秒）即切一個選項 */
	private val silenceMs: Long = 300L,
	/** 切出一個選項時回呼（文字已去除前後空白） */
	private val onSegment: (text: String) -> Unit,
	/** 辨識正常結束（已含最後一段）時回呼，附完整段落清單 */
	private val onDone: (segments: List<String>) -> Unit,
	/** 發生錯誤時回呼（errorCode 為 SpeechRecognizer.ERROR_*） */
	private val onError: (errorCode: Int) -> Unit,
	/** 開始實際聆聽（onReadyForSpeech）時回呼，供 UI 提示「請說話」 */
	private val onReady: () -> Unit = {},
	/**
	 * 是否依停頓切成多段。
	 * - true（預設）：「一口氣唸全部」用，靠停頓把整段切成多個選項。
	 * - false：單格語音輸入用，不中途切段，最終只回一段整句（onDone 的清單僅一個元素）。
	 */
	private val splitOnPause: Boolean = true
) {
	private val handler = Handler(Looper.getMainLooper())
	private var recognizer: SpeechRecognizer? = null

	/** 目前整段辨識到的完整文字（含所有已切與未切片段） */
	private var fullText = ""
	/** 已切出去的字數（fullText 中此索引之前都已成為選項） */
	private var committedLen = 0
	/** 最近一次「排程的靜默檢查」，停頓改變時可取消重排 */
	private var pendingCheck: Runnable? = null
	/** 已送出的所有段落 */
	private val segments = mutableListOf<String>()

	/** 是否可用（裝置有無辨識服務） */
	fun isAvailable(): Boolean = SpeechRecognizer.isRecognitionAvailable(context)

	/** 開始辨識。需先確保已取得 RECORD_AUDIO 權限。 */
	fun start() {
		reset()
		val r = SpeechRecognizer.createSpeechRecognizer(context)
		recognizer = r
		r.setRecognitionListener(listener)
		val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
			putExtra(
				RecognizerIntent.EXTRA_LANGUAGE_MODEL,
				RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
			)
			putExtra(RecognizerIntent.EXTRA_LANGUAGE, "zh-TW")
			putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "zh-TW")
			// 必須開啟 partial 結果，靜默切段才有訊號可用
			putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
		}
		r.startListening(intent)
	}

	/** 主動停止聆聽（讓引擎把目前內容收成最終結果，會走 onResults） */
	fun stop() {
		recognizer?.stopListening()
	}

	/** 釋放資源（離開畫面或取消時呼叫） */
	fun destroy() {
		cancelPendingCheck()
		// 先清掉參照再呼叫 SpeechRecognizer.destroy：setRecognitionListener(null) 不是立刻生效，
		// 有些辨識引擎在 destroy 當下就同步回呼 onError；若參照還在，呼叫端在 onError 裡再呼叫
		// destroy 就會無限遞迴（1.0.6 的 StackOverflowError 閃退）。之後的回呼由 listener 開頭的檢查略過。
		val r = recognizer ?: return
		recognizer = null
		r.setRecognitionListener(null)
		r.destroy()
	}

	private fun reset() {
		cancelPendingCheck()
		fullText = ""
		committedLen = 0
		segments.clear()
	}

	private fun cancelPendingCheck() {
		pendingCheck?.let { handler.removeCallbacks(it) }
		pendingCheck = null
	}

	/** partial 文字更新後，排程一個 [silenceMs] 後的靜默檢查 */
	private fun scheduleSilenceCheck() {
		cancelPendingCheck()
		val lenAtSchedule = fullText.length
		val check = Runnable {
			pendingCheck = null
			// 若這段時間內文字沒再變長 → 視為停頓，切出新片段
			if (fullText.length == lenAtSchedule) {
				commitSegment()
			}
		}
		pendingCheck = check
		handler.postDelayed(check, silenceMs)
	}

	/** 把 committedLen 之後的新增文字切成一個選項 */
	private fun commitSegment() {
		val piece = fullText.substring(committedLen).trim()
		committedLen = fullText.length
		if (piece.isNotEmpty()) {
			segments.add(piece)
			onSegment(piece)
		}
	}

	private val listener = object : RecognitionListener {
		override fun onReadyForSpeech(params: Bundle?) {
			onReady()
		}

		override fun onPartialResults(partialResults: Bundle?) {
			if (recognizer == null) return // 已 destroy
			val text = partialResults
				?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
				?.firstOrNull()
				.orEmpty()
			// partial 結果是「本次聆聽至今的完整文字」，比目前長才更新。
			// 多段模式下重排靜默檢查以偵測停頓切段；單段模式不切，等最終 onResults 整段回。
			if (text.length > fullText.length) {
				fullText = text
				if (splitOnPause) scheduleSilenceCheck()
			}
		}

		override fun onResults(results: Bundle?) {
			if (recognizer == null) return // 已 destroy
			cancelPendingCheck()
			val text = results
				?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
				?.firstOrNull()
				.orEmpty()
			if (text.length > fullText.length) fullText = text
			// 收尾：把最後尚未切出的片段送出
			commitSegment()
			onDone(segments.toList())
		}

		override fun onError(error: Int) {
			if (recognizer == null) return // 已 destroy（含 destroy 當下同步回呼的 ERROR_CLIENT）
			cancelPendingCheck()
			// 沒有任何結果的逾時／無語音，當成「結束但無內容」較友善；其餘回報錯誤
			if (error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT && segments.isNotEmpty()) {
				onDone(segments.toList())
			} else {
				onError(error)
			}
		}

		override fun onEndOfSpeech() {}
		override fun onBeginningOfSpeech() {}
		override fun onRmsChanged(rmsdB: Float) {}
		override fun onBufferReceived(buffer: ByteArray?) {}
		override fun onEvent(eventType: Int, params: Bundle?) {}
	}
}
