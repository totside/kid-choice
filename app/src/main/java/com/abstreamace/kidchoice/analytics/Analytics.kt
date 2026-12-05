package com.abstreamace.kidchoice.analytics

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Bundle
import android.util.Log
import com.google.firebase.FirebaseApp
import com.google.firebase.analytics.FirebaseAnalytics

/** 「開始選擇」時選項的來源：最後一次整組填入手動輸入欄位的方式。 */
enum class OptionSource(val value: String) {
	MANUAL("manual"),
	FAVORITES("favorites"),
	HISTORY("history"),
}

/**
 * 匿名使用數據（Firebase Analytics／GA4），集中所有事件。
 *
 * - 與 kid-puzzle 同一個 Firebase 專案、同一個 GA 資源；事件命名沿用 kid-puzzle 的 snake_case 風格，
 *   布林值一律轉成 `"true"` / `"false"` 字串（Firebase 參數只接受字串／數字）。
 * - **絕不傳送選項文字、語音內容或任何可識別個人的資料**：只送數量、位置、時間、裝置效能。
 * - 識別只用 Firebase 隨機產生、存在本機的 App Instance ID；廣告 ID 與 Android ID 已在
 *   AndroidManifest.xml 關閉。
 * - 離線時 Firebase SDK 會把事件存在本機資料庫，連線後自動補傳（SDK 自有上限與過期機制）。
 * - 沒有 `app/google-services.json`（FirebaseApp 未初始化）時所有方法都是 no-op，不影響 App。
 * - 任何呼叫失敗都吞掉例外：數據收集不該影響 App 本身。
 *
 * 事件清單見 CLAUDE.md「匿名使用數據」一節；新增參數後要到 GA 後台「自訂定義」註冊才看得到。
 */
object Analytics {

	private const val TAG = "KidChoiceAnalytics"

	@Volatile
	private var ga: FirebaseAnalytics? = null

	/** debug 版把每個事件印到 logcat，方便驗證。 */
	private var debugLog = false

	/** 在 [android.app.Application.onCreate] 最前面呼叫。 */
	fun init(context: Context) {
		debugLog = (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
		try {
			if (FirebaseApp.getApps(context).isEmpty()) {
				if (debugLog) Log.i(TAG, "未設定 Firebase（debug 版，或缺 google-services.json），不送使用數據")
				return
			}
			ga = FirebaseAnalytics.getInstance(context)
			// 晶片型號：比較不同手機的語音合成效能用（裝置型號與 Android 版本 GA 會自動收集）
			if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
				setUserProperty("soc_model", Build.SOC_MODEL)
			}
		} catch (e: Throwable) {
			ga = null
			if (debugLog) Log.w(TAG, "Firebase Analytics 初始化失敗", e)
		}
	}

	private fun flag(value: Boolean): String = if (value) "true" else "false"

	private fun log(name: String, vararg params: Pair<String, Any?>) {
		// debug 版沒有 Firebase 設定（見 build.gradle.kts），仍把事件印到 logcat 方便驗證
		val instance = ga
		if (instance == null && !debugLog) return
		val bundle = Bundle()
		for ((key, value) in params) {
			when (value) {
				null -> Unit
				is Boolean -> bundle.putString(key, flag(value))
				is Int -> bundle.putLong(key, value.toLong())
				is Long -> bundle.putLong(key, value)
				is Double -> bundle.putDouble(key, value)
				is Float -> bundle.putDouble(key, value.toDouble())
				else -> bundle.putString(key, value.toString())
			}
		}
		if (debugLog) Log.d(TAG, "$name $bundle")
		try {
			instance?.logEvent(name, bundle)
		} catch (_: Throwable) {
		}
	}

	/** 使用者屬性：名稱 ≤ 24 字元、值 ≤ 36 字元（超過截斷）。 */
	private fun setUserProperty(name: String, value: String) {
		val instance = ga ?: return
		if (value.isBlank() || value == Build.UNKNOWN) return
		if (debugLog) Log.d(TAG, "user_property $name=$value")
		try {
			instance.setUserProperty(name, value.take(36))
		} catch (_: Throwable) {
		}
	}

	// ===== 畫面 =====

	/**
	 * 切換畫面：`setup`（準備選項）／`choice`（選擇畫面）。
	 * `screen_class` 用 `KidChoice`，不用 Activity 的類別名稱：kid-puzzle 也是 `MainActivity`，
	 * 兩個 App 在同一個 GA 資源裡，GA「頁面標題和畫面類別」報表會分不出來（2026-12-03 改）。
	 * 不直接把 Activity 改名：它是桌面圖示的進入點，改名後部分桌面啟動器上已放好的圖示會失效。
	 * 自動收集的事件（user_engagement 等）帶的畫面類別是最後一次 screen_view 的值，所以也會跟著變成 KidChoice。
	 */
	fun logScreenView(screenName: String) =
		log(
			FirebaseAnalytics.Event.SCREEN_VIEW,
			FirebaseAnalytics.Param.SCREEN_NAME to screenName,
			FirebaseAnalytics.Param.SCREEN_CLASS to "KidChoice",
		)

	// ===== 選擇流程 =====

	/**
	 * 按下「開始選擇」並進入選擇畫面。
	 *
	 * @param roundIndex 這次 App 啟動後第幾輪（1 起算）
	 * @param voiceInput 這組選項是否用過單格語音輸入
	 * @param bulkVoice 這組選項是否用過「一口氣唸全部」
	 */
	fun logChoiceStart(
		optionCount: Int,
		source: OptionSource,
		shuffle: Boolean,
		voiceInput: Boolean,
		bulkVoice: Boolean,
		roundIndex: Int,
	) = log(
		"choice_start",
		"option_count" to optionCount,
		"option_source" to source.value,
		"shuffle_enabled" to shuffle,
		"voice_input" to voiceInput,
		"bulk_voice" to bulkVoice,
		"round_index" to roundIndex,
	)

	/** 選擇畫面裡點選一個選項。[position] 從左數第幾個（1 起算）。 */
	fun logOptionTap(position: Int, optionCount: Int) =
		log(
			"option_tap",
			"option_position" to position,
			"option_count" to optionCount,
		)

	/** 向左滑結束選擇畫面。 */
	fun logChoiceEnd(durationSec: Long, tapCount: Int, optionCount: Int, roundIndex: Int) =
		log(
			"choice_end",
			"duration_sec" to durationSec,
			"tap_count" to tapCount,
			"option_count" to optionCount,
			"round_index" to roundIndex,
		)

	// ===== 更新檢查 =====

	/** 連線查到有新版（每次實際連線查到才送；用快取判斷的不送）。與 kid-puzzle 同名。 */
	fun logUpdateAvailable(latestVersion: String, currentVersion: String) =
		log(
			"update_available",
			"latest_version" to latestVersion,
			"current_version" to currentVersion,
		)

	/** 在更新提示對話框按下「下載新版」。與 kid-puzzle 同名。 */
	fun logUpdateDownloadTap(latestVersion: String, currentVersion: String) =
		log(
			"update_download_tap",
			"latest_version" to latestVersion,
			"current_version" to currentVersion,
		)

	// ===== 閃退 =====

	/**
	 * 上一次不正常結束（下次啟動時由 [ExitReporter] 送出）。只送原因代碼、狀態與例外類別，
	 * **不送例外訊息與完整堆疊**。
	 *
	 * @param reason `crash`／`crash_native`／`anr`／`low_memory`／`excessive_resource`／`init_failure`／`signaled`
	 * @param status 原生崩潰或被訊號終止時是訊號編號（11 = SIGSEGV、6 = SIGABRT、9 = SIGKILL）
	 * @param importance 結束時的前景程度：`foreground`／`visible`／`background`
	 * @param screen 當時的畫面：`setup`／`choice`
	 * @param engine 當時的語音引擎狀態：啟動階段、`ready`、`error`
	 * @param synthActive 當時正在合成的數量
	 * @param crashType Java 例外類別（有 cause 時為「外層>根源」）
	 * @param crashSite 例外發生位置「類別.方法:行號」
	 */
	fun logAppExit(
		reason: String,
		status: Int? = null,
		importance: String? = null,
		pssMb: Long? = null,
		rssMb: Long? = null,
		screen: String? = null,
		engine: String? = null,
		synthActive: Int? = null,
		crashType: String? = null,
		crashSite: String? = null,
	) = log(
		"app_exit",
		"exit_reason" to reason,
		"exit_status" to status,
		"exit_importance" to importance,
		"exit_pss_mb" to pssMb,
		"exit_rss_mb" to rssMb,
		"exit_screen" to screen,
		"exit_engine" to engine,
		"exit_synth" to synthActive,
		"crash_type" to crashType,
		"crash_site" to crashSite,
	)

	/**
	 * 背景協程沒接住的例外（已攔下、App 沒有閃退）。以前這類例外會直接讓 App 閃退，
	 * 留著這個事件才知道攔下的是什麼。
	 */
	fun logBackgroundError(error: Throwable) {
		val (type, site) = try {
			ExitReporter.describe(error)
		} catch (_: Throwable) {
			"unknown" to null
		}
		log(
			"background_error",
			"crash_type" to type,
			"crash_site" to site,
		)
	}

	// ===== 語音引擎 =====

	/**
	 * 語音引擎啟動完成。
	 *
	 * @param initMs 從 App 啟動到引擎可用的毫秒數
	 * @param modelCopied 這次是否從 assets 複製了模型（安裝／更新後第一次啟動）
	 */
	fun logTtsEngineReady(initMs: Long, modelCopied: Boolean) =
		log(
			"tts_engine_ready",
			"init_ms" to initMs,
			"model_copied" to modelCopied,
		)

	/**
	 * 語音引擎啟動失敗。只送階段與例外類別名稱，**不送例外訊息**（可能含檔案路徑）。
	 *
	 * @param stage `model_copy`／`zhuyin_load`／`engine_init`
	 */
	fun logTtsEngineError(stage: String, error: Throwable) =
		log(
			"tts_engine_error",
			"error_stage" to stage,
			"error_type" to (error::class.java.simpleName.ifEmpty { "unknown" }),
		)

	/**
	 * 合成一句話的效能（每次實際合成送一次，快取命中不送）。
	 *
	 * @param synthMs 合成花費的毫秒數
	 * @param audioMs 合成出的語音長度（毫秒）
	 * @param charCount 文字的字數（只有數量，不含內容）
	 * @param parallel 開始合成時同時在跑的合成數（含自己；選項是並發預生成的，數字越大單句越慢）
	 * @param cold 是否為這次 App 啟動後的第一次合成
	 */
	fun logTtsSynthesis(synthMs: Long, audioMs: Long, charCount: Int, parallel: Int, cold: Boolean) =
		log(
			"tts_synthesis",
			"synth_ms" to synthMs,
			"audio_ms" to audioMs,
			"char_count" to charCount,
			"parallel" to parallel,
			"cold" to cold,
			// 即時率（合成時間／語音長度），越小越快
			"rtf" to if (audioMs > 0) synthMs.toDouble() / audioMs else null,
		)
}
