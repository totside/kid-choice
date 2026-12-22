package com.abstreamace.kidchoice.update

import android.content.Context
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * 更新檢查（2026-12-01）。
 *
 * Android 版是從 GitHub Release 下載 APK 安裝的，不會自動更新，所以啟動時查一下有沒有新版，
 * 有的話在設定畫面顯示更新圖示（紅點）並自動跳一次更新對話框，按下按鈕用系統的 DownloadManager 下載新的 APK
 * （見 [UpdateDownloader]），下載完成後由 App 開啟安裝畫面（需要 `REQUEST_INSTALL_PACKAGES`）。
 *
 * - 來源：GitHub API 的 `releases/latest`（只會回傳正式版，不含草稿與 pre-release），
 *   tag 格式是 `vX.Y.Z`（由 tools/release.ps1 建立）。
 * - 頻率：**24 小時最多實際連線一次**；之間用快取的最新版本號判斷，所以已知有新版時重開 App 仍會提示。
 * - 提示對話框也是 24 小時最多一次，避免每次打開都被打擾。
 * - 不送任何使用者資料；任何失敗（離線、被限流、格式不對）都安靜略過。
 */
class UpdateChecker(private val context: Context) {

	companion object {
		private const val API_URL = "https://api.github.com/repos/totside/kid-choice/releases/latest"

		/** 固定檔名，GitHub 會自動導到最新版的 APK（與 tools/release.ps1、官網的下載按鈕相同） */
		const val DOWNLOAD_URL = "https://github.com/totside/kid-choice/releases/latest/download/kid-choice.apk"

		private const val PREFS_NAME = "kid_choice_update"
		private const val KEY_LAST_CHECK = "last_check_ms"
		private const val KEY_LATEST = "latest_version"
		private const val KEY_LAST_PROMPT = "last_prompt_ms"

		private const val INTERVAL_MS = 24L * 60 * 60 * 1000
		private const val TIMEOUT_MS = 10_000

		/**
		 * 比較兩個版本號（`1.2.3` 形式，逐段比數字；非數字的尾巴如 `-beta` 忽略）。
		 * 回傳正數表示 [a] 較新。
		 */
		fun compareVersions(a: String, b: String): Int {
			fun parts(v: String) = v.trim().removePrefix("v").split(".").map { seg ->
				seg.takeWhile { it.isDigit() }.toIntOrNull() ?: 0
			}
			val pa = parts(a)
			val pb = parts(b)
			for (i in 0 until maxOf(pa.size, pb.size)) {
				val d = pa.getOrElse(i) { 0 } - pb.getOrElse(i) { 0 }
				if (d != 0) return d
			}
			return 0
		}
	}

	/** 查到的新版資訊 */
	data class UpdateInfo(
		val currentVersion: String,
		val latestVersion: String,
		/** 這次是否真的連線查到（false 表示用的是快取） */
		val fresh: Boolean,
	)

	private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

	/** 目前安裝的版本（build.gradle.kts 的 versionName） */
	val currentVersion: String by lazy {
		try {
			val pm = context.packageManager
			val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
				pm.getPackageInfo(context.packageName, android.content.pm.PackageManager.PackageInfoFlags.of(0))
			} else {
				@Suppress("DEPRECATION")
				pm.getPackageInfo(context.packageName, 0)
			}
			info.versionName ?: "0"
		} catch (_: Throwable) {
			"0"
		}
	}

	/**
	 * 檢查是否有新版；沒有新版或查不到時回傳 null。
	 * 距離上次連線未滿 24 小時就只看快取。
	 */
	suspend fun check(): UpdateInfo? {
		val now = System.currentTimeMillis()
		val lastCheck = prefs.getLong(KEY_LAST_CHECK, 0L)
		var fresh = false
		// 時間被調到過去（lastCheck 在未來）時也重新查
		if (now - lastCheck >= INTERVAL_MS || lastCheck > now) {
			val latest = fetchLatestVersion()
			if (latest != null) {
				prefs.edit().putLong(KEY_LAST_CHECK, now).putString(KEY_LATEST, latest).apply()
				fresh = true
			}
		}
		val latest = prefs.getString(KEY_LATEST, null) ?: return null
		if (compareVersions(latest, currentVersion) <= 0) {
			// 已經是最新版（或已更新過），清掉快取
			if (!fresh) prefs.edit().remove(KEY_LATEST).apply()
			return null
		}
		return UpdateInfo(currentVersion, latest, fresh)
	}

	/** 這次是否該跳提示對話框（24 小時最多一次）。 */
	fun shouldPrompt(): Boolean {
		val now = System.currentTimeMillis()
		val last = prefs.getLong(KEY_LAST_PROMPT, 0L)
		return now - last >= INTERVAL_MS || last > now
	}

	/** 記錄已經跳過提示。 */
	fun markPrompted() {
		prefs.edit().putLong(KEY_LAST_PROMPT, System.currentTimeMillis()).apply()
	}

	/** 向 GitHub 查最新正式版的版本號（去掉開頭的 v）；失敗回傳 null。 */
	private suspend fun fetchLatestVersion(): String? = withContext(Dispatchers.IO) {
		var conn: HttpURLConnection? = null
		try {
			conn = (URL(API_URL).openConnection() as HttpURLConnection).apply {
				connectTimeout = TIMEOUT_MS
				readTimeout = TIMEOUT_MS
				setRequestProperty("Accept", "application/vnd.github+json")
				setRequestProperty("User-Agent", "kid-choice-update-check")
			}
			if (conn.responseCode != HttpURLConnection.HTTP_OK) return@withContext null
			val body = conn.inputStream.bufferedReader().use { it.readText() }
			val tag = JSONObject(body).optString("tag_name").trim()
			tag.removePrefix("v").takeIf { it.isNotEmpty() && it.first().isDigit() }
		} catch (_: Throwable) {
			null
		} finally {
			conn?.disconnect()
		}
	}
}
