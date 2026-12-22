package com.abstreamace.kidchoice.update

import android.app.DownloadManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import java.io.File

/**
 * 用系統的 DownloadManager 下載新版 APK（2026-12-03 起；之前是用瀏覽器開下載網址），下載完成後由 App 自己開安裝畫面。
 *
 * 不用瀏覽器的原因：用 `ACTION_VIEW` 開下載網址時，Chrome 會開一個 Custom Tab 來下載，而 Chromium 約 150 版起
 * 下載 APK 常會「卡在 100%」永遠不會完成：檔案其實已經下載完，但停在 MediaStore 的
 * `Download/.pending-….apk` 暫存狀態，一直沒發布（Chrome 與 Brave 都有回報，疑似是加強版 Safe Browsing
 * 的 APK 掃描卡住，見 brave/brave-browser#57530）。DownloadManager 完全不經過瀏覽器，沒有這個問題。
 *
 * - **App 必須宣告 `REQUEST_INSTALL_PACKAGES`**（2026-12-22 修正）：點「下載完成」通知時，安裝畫面雖然是系統下載服務
 *   開的，但安裝程式把這次安裝算在「排入下載的 App」頭上，沒有宣告這個權限就直接結束、什麼都不顯示
 *   （logcat：`PackageUtil: Requesting uid … needs to declare permission android.permission.REQUEST_INSTALL_PACKAGES`；
 *   童行動動腦在 Galaxy S24 Ultra / Android 17 實測）。之前的版本都沒有宣告，點通知不會安裝。
 *   第一次安裝時，系統會請家長允許「童行選一選」安裝應用程式（設定頁，允許一次即可）。
 * - 更新對話框顯示下載進度，下載完成後按鈕變成「安裝新版」，由 [install] 用 FileProvider 開安裝畫面；
 *   不必依賴通知（通知被滑掉、各家廠商的下載服務行為不同也能裝）。通知仍然保留，點它也能安裝。
 * - 存在 App 專屬的外部儲存空間（`Android/data/<套件>/files/Download/`），任何 Android 版本都不需要儲存權限；
 *   每次下載前清掉舊的 APK；已經裝好新版時 [status] 會刪掉下載的 APK。
 * - DownloadManager 被停用或不能用時，退回用瀏覽器開下載網址（舊的做法）。
 */
object UpdateDownloader {

	private const val PREFS_NAME = "kid_choice_update"
	private const val KEY_DOWNLOAD_ID = "download_id"
	private const val KEY_DOWNLOAD_VERSION = "download_version"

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

	enum class State {
		/** 沒有下載（或檔案已被刪掉、已安裝而清掉） */
		NONE,
		/** 下載中（含等待網路、暫停） */
		RUNNING,
		/** 下載完成，可以安裝 */
		DONE,
		/** 下載失敗 */
		FAILED,
	}

	/**
	 * 最近一次下載的狀態。
	 * @param version 下載時的版本號
	 * @param progress 0～1；不知道總大小時為 null
	 */
	data class Status(val state: State, val version: String?, val progress: Float?)

	enum class InstallResult {
		/** 已開啟安裝畫面 */
		OPENED,
		/** 找不到下載好的檔案 */
		MISSING,
		/** 開不了安裝畫面 */
		FAILED,
	}

	fun start(context: Context, latestVersion: String): Result {
		val app = context.applicationContext
		val prefs = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
		val dm = app.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager
			?: return openInBrowser(context)

		// 已經在下載中就不要重複下載（家長可能連按好幾次）
		val previous = prefs.getLong(KEY_DOWNLOAD_ID, -1L)
		if (previous >= 0 && query(dm, previous)?.state == State.RUNNING) return Result.ALREADY_RUNNING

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
			prefs.edit()
				.putLong(KEY_DOWNLOAD_ID, id)
				.putString(KEY_DOWNLOAD_VERSION, latestVersion)
				.apply()
			Result.STARTED
		} catch (_: Exception) {
			// 下載服務被停用（IllegalArgumentException）或外部儲存不能用等
			openInBrowser(context)
		}
	}

	/**
	 * 最近一次下載的狀態。已經裝好這一版（或更新的版本）時，順便刪掉下載的 APK。
	 * 會讀 APK 檔頭，請在背景執行緒呼叫。
	 */
	fun status(context: Context): Status {
		val app = context.applicationContext
		val prefs = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
		val id = prefs.getLong(KEY_DOWNLOAD_ID, -1L)
		val version = prefs.getString(KEY_DOWNLOAD_VERSION, null)
		val dm = app.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager
			?: return Status(State.NONE, null, null)
		var info = if (id >= 0) query(dm, id) else null
		if (info?.state == State.DONE && info.file?.let { isAlreadyInstalled(app, it) } == true) {
			// APK 不小，裝好之後就刪掉
			try {
				dm.remove(id)
			} catch (_: Exception) {
			}
			info.file?.delete()
			prefs.edit().remove(KEY_DOWNLOAD_ID).remove(KEY_DOWNLOAD_VERSION).apply()
			info = null
		}
		return when {
			info == null -> Status(State.NONE, null, null)
			info.state == State.DONE && info.file?.isFile != true -> Status(State.NONE, null, null) // 檔案被刪了
			else -> Status(info.state, version, info.progress)
		}
	}

	/** 開啟已下載完成的 APK 的安裝畫面。 */
	fun install(context: Context): InstallResult {
		val app = context.applicationContext
		val prefs = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
		val id = prefs.getLong(KEY_DOWNLOAD_ID, -1L)
		val dm = app.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager ?: return InstallResult.FAILED
		val info = if (id >= 0) query(dm, id) else null
		val file = info?.file
		if (info?.state != State.DONE || file == null || !file.isFile) return InstallResult.MISSING
		return try {
			val uri = FileProvider.getUriForFile(app, "${app.packageName}.updates", file)
			context.startActivity(
				Intent(Intent.ACTION_VIEW)
					.setDataAndType(uri, "application/vnd.android.package-archive")
					.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
			)
			InstallResult.OPENED
		} catch (_: Exception) {
			InstallResult.FAILED
		}
	}

	/** 下載的 APK 跟目前 App 是同一個套件，且版本號（versionCode）沒有比較新。 */
	private fun isAlreadyInstalled(context: Context, file: File): Boolean = try {
		val pm = context.packageManager
		@Suppress("DEPRECATION")
		val archive = pm.getPackageArchiveInfo(file.path, 0)
		@Suppress("DEPRECATION")
		val self = pm.getPackageInfo(context.packageName, 0)
		archive != null && archive.packageName == context.packageName &&
			PackageInfoCompat.getLongVersionCode(archive) <= PackageInfoCompat.getLongVersionCode(self)
	} catch (_: Exception) {
		false
	}

	private class DownloadInfo(val state: State, val file: File?, val progress: Float?)

	private fun query(dm: DownloadManager, id: Long): DownloadInfo? = try {
		dm.query(DownloadManager.Query().setFilterById(id)).use { c ->
			if (!c.moveToFirst()) return@use null
			val status = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
			val state = when (status) {
				DownloadManager.STATUS_PENDING,
				DownloadManager.STATUS_RUNNING,
				DownloadManager.STATUS_PAUSED -> State.RUNNING
				DownloadManager.STATUS_SUCCESSFUL -> State.DONE
				else -> State.FAILED
			}
			val localUri = c.getString(c.getColumnIndexOrThrow(DownloadManager.COLUMN_LOCAL_URI))
			val file = localUri?.let { Uri.parse(it) }
				?.takeIf { it.scheme == "file" }
				?.path
				?.let { File(it) }
			val total = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
			val sofar = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
			val progress = if (total > 0) (sofar.toFloat() / total).coerceIn(0f, 1f) else null
			DownloadInfo(state, file, progress)
		}
	} catch (_: Exception) {
		null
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

/** 給 [UpdateDownloader.install] 分享下載好的 APK；獨立子類別，避免跟其他程式庫宣告的 FileProvider 在 manifest 合併時撞名。 */
class UpdateFileProvider : FileProvider()
