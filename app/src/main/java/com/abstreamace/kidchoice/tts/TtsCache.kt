package com.abstreamace.kidchoice.tts

import android.os.SystemClock
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch

/**
 * 選項語音的記憶體快取，用選項文字當 key。
 *
 * 生命週期跨越多次「開始選擇」：不隨離開選項頁清除，而是下一次按「開始選擇」時，
 * 由呼叫端算出「這次要用到的選項文字集合」呼叫 [prune]，只清掉不再用到的舊 entry，
 * 重疊的沿用不重新生成（見 [prewarm] 的「已存在就跳過」邏輯）。
 *
 * 併發：`map` 的「查詢+建立」用 [lock] 保護（避免同一文字被重複建立合成工作），
 * 實際耗時的合成工作在鎖外的協程執行，鎖本身零競爭成本。
 */
class TtsCache(
	private val engine: TtsEngine,
	private val scope: CoroutineScope,
	/** 正在合成的數量有變動時通知（給閃退回報記錄當時狀態用）。 */
	private val onInFlightChanged: (Int) -> Unit = {},
	/** 每次實際合成完成後回報效能數據（給匿名使用數據用，不含文字內容）。 */
	private val onSynthesized: (SynthStats) -> Unit = {},
) {
	/**
	 * 一次合成的效能數據。
	 *
	 * @property parallel 開始合成時同時在跑的合成數（含自己）
	 * @property cold 是否為這次 App 啟動後的第一次合成
	 */
	data class SynthStats(
		val synthMs: Long,
		val audioMs: Long,
		val charCount: Int,
		val parallel: Int,
		val cold: Boolean,
	)

	private val lock = Any()
	private val map = HashMap<String, Deferred<SynthResult?>>()

	// 效能統計用：同時在跑的合成數、是否已合成過
	private val inFlight = AtomicInteger(0)
	private val firstDone = AtomicBoolean(false)

	/** 合成並量測時間；統計回報失敗不影響合成結果。 */
	private fun synthesizeTimed(text: String): SynthResult? {
		val parallel = inFlight.incrementAndGet()
		notifyInFlight(parallel)
		val startedAt = SystemClock.elapsedRealtime()
		try {
			val result = engine.synthesize(text)
			if (result != null && result.sampleRate > 0) {
				val stats = SynthStats(
					synthMs = SystemClock.elapsedRealtime() - startedAt,
					audioMs = result.samples.size * 1000L / result.sampleRate,
					charCount = text.codePointCount(0, text.length),
					parallel = parallel,
					cold = !firstDone.getAndSet(true),
				)
				try {
					onSynthesized(stats)
				} catch (_: Exception) {
				}
			}
			return result
		} finally {
			notifyInFlight(inFlight.decrementAndGet())
		}
	}

	private fun notifyInFlight(count: Int) {
		try {
			onInFlightChanged(count)
		} catch (_: Exception) {
		}
	}

	/** 當前正在朗讀（或正要朗讀）的選項文字；與新傳入相同時忽略該次 [speak]，避免連點重播並消除播放競態。 */
	private var speakingText: String? = null

	/** 對這批選項文字背景並發預生成（已存在快取的文字會跳過，不重複生成）。 */
	fun prewarm(texts: List<String>) {
		synchronized(lock) {
			for (text in texts.distinct()) {
				if (text.isBlank() || map.containsKey(text)) continue
				map[text] = scope.async { synthesizeTimed(text) }
			}
		}
	}

	/**
	 * 朗讀：命中快取（含仍在生成中）就等待完成後播放；未命中則現場丟一個合成任務
	 * （理論上不該發生，因為選項頁已 [prewarm] 全部選項，這裡只是防禦性 fallback）。
	 *
	 * 若傳入文字與當前正在朗讀（或正要朗讀）的相同則忽略，避免小朋友連點同一選項時重複打斷／重播，
	 * 也順帶消除多個 [speak] 協程同時進 [TtsEngine.playSamples] 觸碰同一 AudioTrack 的競態。
	 */
	fun speak(text: String) {
		if (text.isBlank()) return
		val deferred = synchronized(lock) {
			if (text == speakingText) return
			speakingText = text
			map.getOrPut(text) { scope.async { synthesizeTimed(text) } }
		}
		scope.launch {
			try {
				val result = try {
					deferred.await()
				} catch (_: Exception) {
					// 若因 prune 被 cancel 會拋 CancellationException，屬正常流程（已進下一輪選擇）。
					null
				}
				if (result != null) {
					try {
						engine.playSamples(result.samples, result.sampleRate)
					} catch (_: Exception) {
						// 播放失敗只是這次沒聲音，不能讓整個 App 閃退
					}
				}
			} finally {
				synchronized(lock) {
					if (speakingText == text) speakingText = null
				}
			}
		}
	}

	/** 清掉不在 [keep] 內的舊 entry（生成中的直接取消）。keep 內重疊的沿用、不受影響。 */
	fun prune(keep: Set<String>) {
		synchronized(lock) {
			val toRemove = map.keys.filterNot { it in keep }
			for (key in toRemove) {
				map.remove(key)?.let { deferred ->
					if (deferred.isActive) deferred.cancel()
				}
			}
			// 若正在朗讀的選項已不在新一輪集合內，清掉標記，以免下一輪同名選項被誤忽略。
			if (speakingText !in keep) speakingText = null
		}
	}
}
