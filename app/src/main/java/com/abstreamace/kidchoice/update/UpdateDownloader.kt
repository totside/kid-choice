package com.abstreamace.kidchoice.update

import android.app.DownloadManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment

/**
 * 用系統的 DownloadManager 下載新版 APK（2026-12-03 起；之前是用瀏覽器開下載網址）。
 *
 * 改的原因：用 `ACTION_VIEW` 開下載網址時，Chrome 會開一個 Custom Tab 來下載，而 Chromium 約 150 版起
 * 下載 APK 常會「卡在 100%」永遠不會完成：檔案其實已經下載完，但停在 MediaStore 的
 * `Download/.pending-….apk` 暫存狀態，一直沒發布（Chrome 與 Brave 都有回報，疑似是加強版 Safe Browsing
 * 的 APK 掃描卡住，見 brave/brave-browser#57530）。DownloadManager 完全不經過瀏覽器，沒有這個問題。
 *
 * - 下載進度與完成都顯示在系統通知（由系統的下載服務發出，App 不需要通知權限）；
 *   家長點「下載完成」的通知就會開啟安裝畫面。
 * - **App 仍然不需要 `REQUEST_INSTALL_PACKAGES`**：安裝畫面是系統下載服務開啟的，不是 App 開的。
 *   第一次安裝時系統可能會要求允許「下載」或「檔案」App 安裝未知來源的應用程式。
 * - 存在 App 專屬的外部儲存空間（`Android/data/<套件>/files/Download/`），任何 Android 版本都不需要儲存權限；
 *   每次下載前清掉舊的 APK，不會越積越多。
 * - DownloadManager 被停用或不能用時，退回用瀏覽器開下載網址（舊的做法）。
 */
object UpdateDownloader {

	private const val PREFS_NAME = "kid_choice_update"
	private const val KEY_DOWNLOAD_ID = "download_id"

	enum class Result {
		/** 已交給系統下載 */
		STARTED,
		/** 上一次的下載還在進行中，沒有重複下載 */
		ALREADY_RUNNING,
		/** DownloadManager 不能用，改用瀏覽器開下載網址 */
		BROWSER,
		/** 都失敗了（沒有可用的下載服務也沒有瀏覽器） */
		FAILED,
	}

	fun start(context: Context, latestVersion: String): Result {
		val app = context.applicationContext
		val prefs = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
		val dm = app.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager
			?: return openInBrowser(context)

		// 已經在下載中就不要重複下載（家長可能連按好幾次）
		val previous = prefs.getLong(KEY_DOWNLOAD_ID, -1L)
		if (previous >= 0 && isRunning(dm, previous)) return Result.ALREADY_RUNNING

		return try {
			val dir = app.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
			dir?.listFiles { f -> f.name.endsWith(".apk") }?.forEach { it.delete() }

			val request = DownloadManager.Request(Uri.parse(UpdateChecker.DOWNLOAD_URL))
				.setTitle("童行選一選 $latestVersion")
				.setDescription("下載完成後，點這則通知安裝新版")
				.setMimeType("application/vnd.android.package-archive")
				.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
				.setDestinationInExternalFilesDir(app, Environment.DIRECTORY_DOWNLOADS, "kid-choice-$latestVersion.apk")
			val id = dm.enqueue(request)
			prefs.edit().putLong(KEY_DOWNLOAD_ID, id).apply()
			Result.STARTED
		} catch (_: Exception) {
			// 下載服務被停用（IllegalArgumentException）或外部儲存不能用等
			openInBrowser(context)
		}
	}

	private fun isRunning(dm: DownloadManager, id: Long): Boolean = try {
		dm.query(DownloadManager.Query().setFilterById(id)).use { c ->
			if (!c.moveToFirst()) return@use false
			val status = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
			status == DownloadManager.STATUS_PENDING ||
				status == DownloadManager.STATUS_RUNNING ||
				status == DownloadManager.STATUS_PAUSED
		}
	} catch (_: Exception) {
		false
	}

	private fun openInBrowser(context: Context): Result = try {
		context.startActivity(
			Intent(Intent.ACTION_VIEW, Uri.parse(UpdateChecker.DOWNLOAD_URL))
				.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
		)
		Result.BROWSER
	} catch (_: ActivityNotFoundException) {
		Result.FAILED
	}
}
