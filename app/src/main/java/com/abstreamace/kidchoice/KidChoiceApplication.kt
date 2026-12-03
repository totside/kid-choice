package com.abstreamace.kidchoice

import android.app.Application
import android.os.SystemClock
import com.abstreamace.kidchoice.analytics.Analytics
import com.abstreamace.kidchoice.analytics.ExitReporter
import com.abstreamace.kidchoice.tts.ModelManager
import com.abstreamace.kidchoice.tts.TtsCache
import com.abstreamace.kidchoice.tts.TtsEngine
import com.abstreamace.kidchoice.zhuyin.ZhuyinDict
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * App 層級的語音引擎容器：TtsEngine + 快取 + 啟動狀態，皆不隨 Activity/畫面重建
 * （App 啟動即開始載入模型，全程存活到 process 結束）。
 */
class KidChoiceApplication : Application() {

	/** App 存活期間的 CoroutineScope，不隨任何畫面銷毀。 */
	// 背景協程沒接住的例外原本會讓整個 App 閃退；這裡記成 app_exit（handled）後吞掉
	private val appScope = CoroutineScope(
		SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, e ->
			Analytics.logBackgroundError(e)
		}
	)

	sealed interface EngineState {
		data object Loading : EngineState
		data object Ready : EngineState
		data class Error(val message: String) : EngineState
	}

	private val _engineState = MutableStateFlow<EngineState>(EngineState.Loading)
	val engineState: StateFlow<EngineState> = _engineState.asStateFlow()

	// 只有 Ready 狀態下才非 null，避免對外暴露「可能還沒好」的裸物件。
	private var ttsEngine: TtsEngine? = null
	private var cache: TtsCache? = null

	override fun onCreate() {
		super.onCreate()
		Analytics.init(this)
		ExitReporter.install(this)
		appScope.launch(Dispatchers.IO) { ExitReporter.reportPrevious(this@KidChoiceApplication) }
		val startedAt = SystemClock.elapsedRealtime()
		appScope.launch {
			// 目前進行到的階段，失敗時回報（只送階段與例外類別，不送訊息）
			var stage = "model_copy"
			ExitReporter.setEngine(stage)
			try {
				val modelManager = ModelManager(this@KidChoiceApplication)
				val modelCopied = withContext(Dispatchers.IO) {
					val wasReady = modelManager.isReady()
					modelManager.ensureModel { }
					!wasReady
				}
				stage = "zhuyin_load"
				ExitReporter.setEngine(stage)
				val dict = ZhuyinDict.load(this@KidChoiceApplication)
				stage = "engine_init"
				ExitReporter.setEngine(stage)
				val engine = withContext(Dispatchers.Default) { TtsEngine(modelManager, dict) }
				ttsEngine = engine
				cache = TtsCache(engine, appScope, ExitReporter::setSynthActive) { stats ->
					Analytics.logTtsSynthesis(
						synthMs = stats.synthMs,
						audioMs = stats.audioMs,
						charCount = stats.charCount,
						parallel = stats.parallel,
						cold = stats.cold,
					)
				}
				_engineState.value = EngineState.Ready
				ExitReporter.setEngine("ready")
				Analytics.logTtsEngineReady(SystemClock.elapsedRealtime() - startedAt, modelCopied)
			} catch (e: Exception) {
				_engineState.value = EngineState.Error(e.message ?: "初始化失敗")
				ExitReporter.setEngine("error")
				Analytics.logTtsEngineError(stage, e)
			}
		}
	}

	/** 朗讀：命中快取秒播，否則走即時合成 fallback。非 Ready 狀態下 no-op（UI 已用按鈕防呆）。 */
	fun speak(text: String) {
		if (_engineState.value is EngineState.Ready) cache?.speak(text)
	}

	fun stopSpeak() {
		ttsEngine?.stop()
	}

	/** 進入選項頁時呼叫：對這批選項文字背景並發預生成。 */
	fun prewarmCache(texts: List<String>) {
		if (_engineState.value is EngineState.Ready) cache?.prewarm(texts)
	}

	/** 下一次「開始選擇」時呼叫：清掉不在這次選項集合內的舊快取。 */
	fun pruneCache(keep: Set<String>) {
		if (_engineState.value is EngineState.Ready) cache?.prune(keep)
	}
}
