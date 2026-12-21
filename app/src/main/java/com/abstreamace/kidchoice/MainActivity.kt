package com.abstreamace.kidchoice

import android.Manifest
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.SpeechRecognizer
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.core.content.ContextCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

class MainActivity : ComponentActivity() {

	private val app get() = application as KidChoiceApplication

	// 由 Compose 設定的 callback：單格語音辨識文字寫回對應欄位
	private var onVoiceResult: ((index: Int, text: String) -> Unit)? = null
	// 「一口氣唸全部」整組辨識完的多段選項 callback
	private var onBulkVoiceResult: ((segments: List<String>) -> Unit)? = null

	// 兩種語音輸入共用同一個辨識器（單格＝單段模式、bulk＝多段模式），同時間僅一個進行
	private var voiceRecognizer: BulkVoiceRecognizer? = null

	// 取得 RECORD_AUDIO 權限後要執行的動作（單格或 bulk）；權限本就有則直接執行
	private var pendingVoiceAction: (() -> Unit)? = null

	// RECORD_AUDIO 執行期權限：直接接 SpeechRecognizer 必須自行請求。
	// 授權後執行待定的語音動作；拒絕則提示。
	private val recordAudioPermissionLauncher =
		registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
			if (granted) {
				pendingVoiceAction?.invoke()
			} else {
				Toast.makeText(this, R.string.voice_need_mic_permission, Toast.LENGTH_LONG).show()
			}
			pendingVoiceAction = null
		}

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		enableEdgeToEdge()
		// 選擇畫面時保持螢幕恆亮，避免小朋友看到一半熄屏
		window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

		setContent {
			val engineState by app.engineState.collectAsState()
			KidChoiceApp(
				engineState = engineState,
				onSpeak = { app.speak(it) },
				onStopSpeak = { app.stopSpeak() },
				onEnterChoice = { texts -> app.prewarmCache(texts) },
				onPruneCache = { texts -> app.pruneCache(texts.toSet()) },
				onStartVoice = { index -> startVoiceInput(index) },
				registerVoiceCallback = { cb -> onVoiceResult = cb },
				onStartBulkVoice = { startBulkVoiceInput() },
				registerBulkVoiceCallback = { cb -> onBulkVoiceResult = cb },
				onScreenChange = { screen, systemDark -> applyScreenMode(screen, systemDark) }
			)
		}
	}

	/**
	 * 依目前畫面調整螢幕方向、系統列顯示與圖示顏色：
	 * - 設定畫面：直向，顯示系統列（內容預留空間），圖示顏色跟隨系統深淺色
	 * - 選擇畫面：橫向（兩種橫向都支援），沉浸式全螢幕隱藏系統列（避免小朋友誤觸）
	 *
	 * @param systemDark 系統目前是否為深色模式（用來決定設定畫面狀態列圖示顏色）
	 */
	private fun applyScreenMode(screen: Screen, systemDark: Boolean) {
		requestedOrientation = when (screen) {
			Screen.SETUP -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
			// 兩種橫向都跟著感應器轉（不受系統「自動旋轉」開關影響），手機怎麼拿都是正的
			Screen.CHOICE -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
		}

		val controller = WindowInsetsControllerCompat(window, window.decorView)
		when (screen) {
			Screen.CHOICE -> {
				// 沉浸式：隱藏狀態列與導覽列，由邊緣滑動才暫時顯示
				controller.systemBarsBehavior =
					WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
				controller.hide(WindowInsetsCompat.Type.systemBars())
				// 選擇畫面固定淺色背景，系統列圖示用深色（雖然已隱藏，邊緣滑出時才正確）
				controller.isAppearanceLightStatusBars = true
				controller.isAppearanceLightNavigationBars = true
			}
			Screen.SETUP -> {
				// 顯示系統列，內容由 Compose 端預留 insets 空間
				controller.show(WindowInsetsCompat.Type.systemBars())
				// 跟隨系統：深色背景→淺色圖示；淺色背景→深色圖示
				controller.isAppearanceLightStatusBars = !systemDark
				controller.isAppearanceLightNavigationBars = !systemDark
			}
		}
	}

	/**
	 * 共用權限關卡：確認辨識服務可用、確保 RECORD_AUDIO 權限後執行 [action]。
	 * 單格與「一口氣唸全部」都經由此處，故兩者體驗（無 Google 對話框、Toast 提示）一致。
	 */
	private fun ensureMicThen(action: () -> Unit) {
		if (!SpeechRecognizer.isRecognitionAvailable(this)) {
			Toast.makeText(this, R.string.voice_unavailable, Toast.LENGTH_SHORT).show()
			return
		}
		val granted = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
			PackageManager.PERMISSION_GRANTED
		if (granted) {
			action()
		} else {
			pendingVoiceAction = action
			recordAudioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
		}
	}

	/**
	 * 單格語音輸入：用 SpeechRecognizer（單段模式，無 Google 對話框），辨識完整句回填該欄位。
	 * 與「一口氣唸全部」共用同一套辨識器，只差不依停頓切段。
	 */
	private fun startVoiceInput(index: Int) {
		ensureMicThen {
			releaseVoiceRecognizer()
			voiceRecognizer = BulkVoiceRecognizer(
				context = this,
				splitOnPause = false,                       // 單段模式：不切段
				onSegment = { },                            // 單段不需逐段回呼
				onDone = { all ->
					releaseVoiceRecognizer()
					val text = all.firstOrNull().orEmpty()
					if (text.isNotBlank()) {
						onVoiceResult?.invoke(index, text)
					} else {
						Toast.makeText(this, R.string.voice_empty, Toast.LENGTH_SHORT).show()
					}
				},
				onError = { _ ->
					releaseVoiceRecognizer()
					Toast.makeText(this, R.string.voice_unavailable, Toast.LENGTH_SHORT).show()
				},
				onReady = {
					Toast.makeText(this, R.string.voice_listening, Toast.LENGTH_SHORT).show()
				}
			)
			voiceRecognizer?.start()
		}
	}

	/** 啟動「一口氣唸全部」整段語音辨識（停頓分隔）。 */
	private fun startBulkVoiceInput() {
		ensureMicThen { beginBulkVoiceInput() }
	}

	/** 權限確認後真正建立辨識器並開始；辨識結果整組透過 onBulkVoiceResult 回傳給 Compose。 */
	private fun beginBulkVoiceInput() {
		releaseVoiceRecognizer()
		val segments = mutableListOf<String>()
		voiceRecognizer = BulkVoiceRecognizer(
			context = this,
			onSegment = { text -> segments.add(text) },
			onDone = { all ->
				releaseVoiceRecognizer()
				if (all.isNotEmpty()) {
					onBulkVoiceResult?.invoke(all)
				} else {
					Toast.makeText(this, R.string.voice_bulk_empty, Toast.LENGTH_SHORT).show()
				}
			},
			onError = { _ ->
				releaseVoiceRecognizer()
				// 若中途已切出一些段落，仍套用；否則提示失敗
				if (segments.isNotEmpty()) {
					onBulkVoiceResult?.invoke(segments.toList())
				} else {
					Toast.makeText(this, R.string.voice_unavailable, Toast.LENGTH_SHORT).show()
				}
			},
			onReady = {
				Toast.makeText(this, R.string.voice_bulk_listening, Toast.LENGTH_SHORT).show()
			}
		)
		voiceRecognizer?.start()
	}

	override fun onDestroy() {
		releaseVoiceRecognizer()
		super.onDestroy()
	}

	/**
	 * 釋放語音辨識器。先清掉欄位再 destroy：辨識引擎可能在 destroy 當下同步回呼 onError，
	 * 回呼裡又會呼叫這裡，欄位還在就會重入（1.0.6 的 StackOverflowError 閃退）。
	 */
	private fun releaseVoiceRecognizer() {
		val r = voiceRecognizer ?: return
		voiceRecognizer = null
		r.destroy()
	}
}
