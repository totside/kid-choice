package com.abstreamace.kidchoice.analytics

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import androidx.annotation.RequiresApi

/**
 * 閃退回報：App 下次啟動時，把上一次「不正常結束」的原因送成 `app_exit` 事件。
 *
 * - Android 11（API 30）以上：讀系統的 [ApplicationExitInfo]（Java 崩潰、原生崩潰、ANR、記憶體不足等）。
 *   當時所在的畫面、語音引擎狀態、正在合成的數量用 [ActivityManager.setProcessStateSummary]
 *   隨程序存在系統裡，結束後由 [ApplicationExitInfo.getProcessStateSummary] 取回，不必自己寫檔。
 * - Java 層崩潰另外用 [Thread.UncaughtExceptionHandler] 記下例外類別與發生位置（類別.方法:行號），
 *   Android 11 以下只靠這一條（拿不到原生崩潰與記憶體不足）。
 * - 隱私：**不送例外訊息與完整堆疊**（訊息可能含選項文字或檔案路徑），只送類別名稱與一個堆疊位置。
 * - 所有步驟失敗都吞掉例外：回報機制本身不該再造成閃退。
 */
object ExitReporter {

	private const val PREFS = "kid_choice_exit"
	private const val KEY_LAST_EXIT_TS = "last_exit_ts"
	private const val KEY_CRASH_TS = "crash_ts"
	private const val KEY_CRASH_TYPE = "crash_type"
	private const val KEY_CRASH_SITE = "crash_site"

	/** 第一次啟用時，只回報這段時間內的舊紀錄。 */
	private const val FIRST_RUN_WINDOW_MS = 7L * 24 * 60 * 60 * 1000

	/** 例外處理器記下的時間與系統紀錄的時間，差距在這之內視為同一次崩潰。 */
	private const val CRASH_MATCH_MS = 10_000L

	/** 一次啟動最多回報幾筆（系統大約保留十幾筆）。 */
	private const val MAX_REPORTS = 5

	private const val PARAM_MAX = 100

	private var prefs: SharedPreferences? = null
	private var activityManager: ActivityManager? = null

	// 目前的狀態（寫進 process state summary）
	@Volatile private var screen = "none"
	@Volatile private var engine = "loading"
	@Volatile private var synthActive = 0

	/** 在 [android.app.Application.onCreate] 呼叫（[Analytics.init] 之後）。 */
	fun install(context: Context) {
		try {
			prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
			activityManager = context.getSystemService(ActivityManager::class.java)
			installCrashHandler()
			pushState()
		} catch (_: Throwable) {
		}
	}

	// ===== 狀態追蹤 =====

	/** 目前畫面：`setup`／`choice`。 */
	fun setScreen(name: String) {
		screen = name
		pushState()
	}

	/** 語音引擎狀態：啟動中的階段（`model_copy`／`zhuyin_load`／`engine_init`）、`ready`、`error`。 */
	fun setEngine(state: String) {
		engine = state
		pushState()
	}

	/** 正在合成的數量（原生崩潰多半發生在合成中，用來判斷是不是語音引擎）。 */
	fun setSynthActive(count: Int) {
		synthActive = count
		pushState()
	}

	private fun pushState() {
		if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
		val am = activityManager ?: return
		try {
			// 上限 128 位元組
			am.setProcessStateSummary("s=$screen;e=$engine;n=$synthActive".toByteArray(Charsets.UTF_8))
		} catch (_: Throwable) {
		}
	}

	private fun parseState(bytes: ByteArray?): Map<String, String> {
		if (bytes == null) return emptyMap()
		return try {
			String(bytes, Charsets.UTF_8).split(';').mapNotNull {
				val i = it.indexOf('=')
				if (i > 0) it.substring(0, i) to it.substring(i + 1) else null
			}.toMap()
		} catch (_: Throwable) {
			emptyMap()
		}
	}

	// ===== Java 例外 =====

	private fun installCrashHandler() {
		val previous = Thread.getDefaultUncaughtExceptionHandler()
		Thread.setDefaultUncaughtExceptionHandler { thread, error ->
			try {
				recordCrash(error)
			} catch (_: Throwable) {
			}
			if (previous != null) {
				previous.uncaughtException(thread, error)
			} else {
				android.os.Process.killProcess(android.os.Process.myPid())
				kotlin.system.exitProcess(10)
			}
		}
	}

	private fun recordCrash(error: Throwable) {
		val (type, site) = describe(error)
		// 程序即將結束，必須同步寫入
		prefs?.edit()
			?.putLong(KEY_CRASH_TS, System.currentTimeMillis())
			?.putString(KEY_CRASH_TYPE, type)
			?.putString(KEY_CRASH_SITE, site)
			?.commit()
	}

	/** 例外的類別（有 cause 時為「外層>根源」）與發生位置「類別.方法:行號」；不含訊息。 */
	internal fun describe(error: Throwable): Pair<String, String?> {
		var root = error
		while (root.cause != null && root.cause !== root) root = root.cause!!
		val outerName = error::class.java.simpleName.ifEmpty { "unknown" }
		val rootName = root::class.java.simpleName.ifEmpty { "unknown" }
		val type = if (root === error) outerName else "$outerName>$rootName"
		// 優先找本專案或 sherpa 的堆疊位置，找不到才用最上層
		val frames = root.stackTrace
		val frame = frames.firstOrNull {
			it.className.startsWith("com.abstreamace.") || it.className.startsWith("com.k2fsa.")
		} ?: frames.firstOrNull()
		val site = frame?.let { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" }
		return type.take(PARAM_MAX) to site?.take(PARAM_MAX)
	}

	// ===== 啟動時回報 =====

	/** 回報上一次（以及之前未回報）的不正常結束。會呼叫系統服務，請在背景執行緒呼叫。 */
	fun reportPrevious(context: Context) {
		val p = prefs ?: return
		try {
			val crashTs = p.getLong(KEY_CRASH_TS, 0L)
			val crashType = p.getString(KEY_CRASH_TYPE, null)
			val crashSite = p.getString(KEY_CRASH_SITE, null)
			if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
				reportFromSystem(context, p, crashTs, crashType, crashSite)
			} else if (crashTs > 0) {
				Analytics.logAppExit(
					reason = "crash",
					crashType = crashType,
					crashSite = crashSite,
				)
			}
			if (crashTs > 0) {
				p.edit().remove(KEY_CRASH_TS).remove(KEY_CRASH_TYPE).remove(KEY_CRASH_SITE).apply()
			}
		} catch (_: Throwable) {
		}
	}

	@RequiresApi(Build.VERSION_CODES.R)
	private fun reportFromSystem(
		context: Context,
		p: SharedPreferences,
		crashTs: Long,
		crashType: String?,
		crashSite: String?,
	) {
		val am = activityManager ?: return
		val now = System.currentTimeMillis()
		val lastTs = p.getLong(KEY_LAST_EXIT_TS, -1L)
		val since = if (lastTs < 0) now - FIRST_RUN_WINDOW_MS else lastTs
		val records = am.getHistoricalProcessExitReasons(context.packageName, 0, 0)
			.filter { it.timestamp > since && it.processName == context.packageName }
			.sortedBy { it.timestamp }
		val newest = maxOf(lastTs, records.maxOfOrNull { it.timestamp } ?: 0L)
		val reportable = records.mapNotNull { info -> reasonName(info)?.let { info to it } }
		for ((info, reason) in reportable.takeLast(MAX_REPORTS)) {
			val state = parseState(info.processStateSummary)
			val matched = info.reason == ApplicationExitInfo.REASON_CRASH &&
				crashTs > 0 && kotlin.math.abs(info.timestamp - crashTs) < CRASH_MATCH_MS
			Analytics.logAppExit(
				reason = reason,
				status = info.status,
				importance = importanceName(info.importance),
				pssMb = info.pss / 1024,
				rssMb = info.rss / 1024,
				screen = state["s"],
				engine = state["e"],
				synthActive = state["n"]?.toIntOrNull(),
				crashType = if (matched) crashType else null,
				crashSite = if (matched) crashSite else null,
			)
		}
		// 沒有舊紀錄也要記下起點，之後才不會重送第一次的 7 天窗
		p.edit().putLong(KEY_LAST_EXIT_TS, maxOf(newest, if (lastTs < 0) now else 0L)).apply()
	}

	/** 只回報使用者可能感受到「閃退」的原因；正常結束、使用者自己關掉、更新等回傳 null。 */
	@RequiresApi(Build.VERSION_CODES.R)
	private fun reasonName(info: ApplicationExitInfo): String? {
		val inForeground = info.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE
		return when (info.reason) {
			ApplicationExitInfo.REASON_CRASH -> "crash"
			ApplicationExitInfo.REASON_CRASH_NATIVE -> "crash_native"
			ApplicationExitInfo.REASON_ANR -> "anr"
			ApplicationExitInfo.REASON_LOW_MEMORY -> "low_memory"
			ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "excessive_resource"
			ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "init_failure"
			// 被訊號終止：在背景被系統回收很常見，只回報前景時發生的
			ApplicationExitInfo.REASON_SIGNALED -> if (inForeground) "signaled" else null
			else -> null
		}
	}

	private fun importanceName(importance: Int): String = when {
		importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND -> "foreground"
		importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE -> "visible"
		else -> "background"
	}
}
