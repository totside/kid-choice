package com.abstreamace.kidchoice

import android.os.SystemClock
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import com.abstreamace.kidchoice.analytics.Analytics
import com.abstreamace.kidchoice.analytics.ExitReporter
import com.abstreamace.kidchoice.analytics.OptionSource
import com.abstreamace.kidchoice.update.UpdateChecker
import com.abstreamace.kidchoice.update.UpdateDownloader
import com.abstreamace.kidchoice.zhuyin.ZhuyinChar
import com.abstreamace.kidchoice.zhuyin.ZhuyinDict

/** 選項數量上下限（手動輸入、套用常用／歷史、整段語音皆共用） */
const val MIN_CHOICE_OPTIONS = 2
const val MAX_CHOICE_OPTIONS = 4

/** App 的兩個畫面狀態 */
enum class Screen { SETUP, CHOICE }

/** 進入選擇畫面的一個選項：朗讀用原文，顯示用逐字注音 */
data class ChoiceOption(val text: String, val chars: List<ZhuyinChar>)

/** 設定畫面初始的兩個空選項 */
private fun initialOptions() = mutableStateListOf("", "")

/**
 * App 根組件，負責在「設定畫面」與「選擇畫面」之間切換，
 * 並把語音 / TTS 的操作往下傳遞。
 *
 * @param onScreenChange 畫面切換或系統深淺色變動時通知 Activity，
 *        用來調整螢幕方向、沉浸式與系統列圖示顏色。
 *        參數為（目前畫面, 系統是否為深色）。
 */
@Composable
fun KidChoiceApp(
	engineState: KidChoiceApplication.EngineState,
	onSpeak: (String) -> Unit,
	onStopSpeak: () -> Unit,
	onEnterChoice: (texts: List<String>) -> Unit,
	onPruneCache: (keep: List<String>) -> Unit,
	onStartVoice: (index: Int) -> Unit,
	registerVoiceCallback: (cb: (index: Int, text: String) -> Unit) -> Unit,
	onStartBulkVoice: () -> Unit,
	registerBulkVoiceCallback: (cb: (segments: List<String>) -> Unit) -> Unit,
	onScreenChange: (screen: Screen, systemDark: Boolean) -> Unit
) {
	var screen by remember { mutableStateOf(Screen.SETUP) }

	// 設定畫面跟隨系統深淺色；選擇畫面固定淺色
	val systemDark = isSystemInDarkTheme()

	// 畫面或系統深淺色變動時通知 Activity 調整方向、沉浸式與系統列圖示
	LaunchedEffect(screen, systemDark) {
		onScreenChange(screen, systemDark)
	}

	// 匿名使用數據：畫面切換（也記給閃退回報，知道當時在哪個畫面）
	LaunchedEffect(screen) {
		val name = when (screen) {
			Screen.SETUP -> "setup"
			Screen.CHOICE -> "choice"
		}
		ExitReporter.setScreen(name)
		Analytics.logScreenView(name)
	}

	val colorScheme = when (screen) {
		Screen.SETUP -> if (systemDark) DarkColors else LightColors
		Screen.CHOICE -> LightColors
	}

	MaterialTheme(colorScheme = colorScheme) {
		Surface(
			modifier = Modifier.fillMaxSize(),
			color = colorScheme.background
		) {
			// 設定畫面正在編輯的選項；選擇畫面確認後的選項（含注音）另外保存
			val options = remember { initialOptions() }
			var chosenOptions by remember { mutableStateOf(emptyList<ChoiceOption>()) }

			// 首次進入選擇畫面前的操作提示對話框：非 null 時顯示，內容為「待進入的選項」
			var pendingHintConfirm by remember { mutableStateOf<List<String>?>(null) }

			// 常用選項／歷史紀錄的儲存層
			val context = LocalContext.current
			val repository = remember { OptionRepository(context) }

			// 原生注音引擎（載入 assets 資料庫）。非同步載入，載入前 annotate 退回無注音。
			var zhuyinDict by remember { mutableStateOf<ZhuyinDict?>(null) }
			LaunchedEffect(Unit) {
				zhuyinDict = ZhuyinDict.load(context)
			}
			val scope = rememberCoroutineScope()

			// 更新檢查：啟動時查一次（24 小時最多連線一次），有新版就在設定畫面跳提示（24 小時最多一次）
			val updateChecker = remember { UpdateChecker(context) }
			var updateInfo by remember { mutableStateOf<UpdateChecker.UpdateInfo?>(null) }
			LaunchedEffect(Unit) {
				val info = updateChecker.check() ?: return@LaunchedEffect
				if (info.fresh) Analytics.logUpdateAvailable(info.latestVersion, info.currentVersion)
				if (updateChecker.shouldPrompt()) updateInfo = info
			}

			// 匿名使用數據用的統計（只記數量與方式，不記文字）：
			// 這組選項最後一次整組填入的來源、是否用過語音輸入，以及選擇畫面的輪次、開始時間、點選次數
			var optionSource by remember { mutableStateOf(OptionSource.MANUAL) }
			var usedVoiceInput by remember { mutableStateOf(false) }
			var usedBulkVoice by remember { mutableStateOf(false) }
			var roundIndex by remember { mutableIntStateOf(0) }
			var choiceStartedAt by remember { mutableLongStateOf(0L) }
			var tapCount by remember { mutableIntStateOf(0) }

			// 真正進入選擇畫面：記錄歷史、算注音、切畫面。由 onStart（提示已關閉時）
			// 或操作提示對話框按「繼續」後呼叫。
			val enterChoice: (List<String>) -> Unit = { confirmed ->
				roundIndex++
				tapCount = 0
				choiceStartedAt = SystemClock.elapsedRealtime()
				Analytics.logChoiceStart(
					optionCount = confirmed.size,
					source = optionSource,
					shuffle = repository.shuffleEnabled,
					voiceInput = usedVoiceInput,
					bulkVoice = usedBulkVoice,
					roundIndex = roundIndex,
				)
				repository.recordHistory(confirmed)
				onStopSpeak()
				// 清掉不在這次選項集合內的舊語音快取，重疊的沿用不重新生成；
				// 接著對這次選項背景並發預生成，讓進入選擇畫面後點選能秒播。
				onPruneCache(confirmed)
				onEnterChoice(confirmed)
				scope.launch {
					val dict = zhuyinDict
					chosenOptions = confirmed.map { text ->
						val chars = dict?.annotate(text)
							?: text.map { ZhuyinChar(it.toString(), "") }
						ChoiceOption(text, chars)
					}
					screen = Screen.CHOICE
				}
			}

			// 把語音辨識結果寫回對應欄位的 callback 註冊給 Activity
			registerVoiceCallback { index, text ->
				if (index in options.indices) {
					options[index] = text
					usedVoiceInput = true
				}
			}

			// 「一口氣唸全部」的多段結果：整組取代手動輸入內容（最多取前 MAX_CHOICE_OPTIONS 段）。
			// 與套用常用／歷史組同邏輯（clear + addAll），保持行為一致。
			registerBulkVoiceCallback { segments ->
				val taken = segments.take(MAX_CHOICE_OPTIONS)
				if (taken.isNotEmpty()) {
					options.clear()
					options.addAll(taken)
					// 整組換成語音唸的內容，來源回到手動輸入
					optionSource = OptionSource.MANUAL
					usedBulkVoice = true
				}
			}

			when (screen) {
				Screen.SETUP -> SetupScreen(
					engineState = engineState,
					options = options,
					repository = repository,
					onStartVoice = onStartVoice,
					onStartBulkVoice = onStartBulkVoice,
					onApplyGroup = { group, source ->
						// 整組取代手動輸入的內容
						options.clear()
						options.addAll(group)
						optionSource = source
						usedVoiceInput = false
						usedBulkVoice = false
					},
					onStart = { confirmed ->
						// 首次（提示尚未永久關閉）先跳操作提示對話框；之後直接進入。
						if (repository.choiceHintDismissed) {
							enterChoice(confirmed)
						} else {
							pendingHintConfirm = confirmed
						}
					}
				)

				Screen.CHOICE -> ChoiceScreen(
					options = chosenOptions,
					onSpeak = onSpeak,
					onTap = { slot ->
						tapCount++
						Analytics.logOptionTap(position = slot + 1, optionCount = chosenOptions.size)
					},
					onFinish = {
						Analytics.logChoiceEnd(
							durationSec = (SystemClock.elapsedRealtime() - choiceStartedAt) / 1000,
							tapCount = tapCount,
							optionCount = chosenOptions.size,
							roundIndex = roundIndex,
						)
						// 下一組從空白的手動輸入開始
						optionSource = OptionSource.MANUAL
						usedVoiceInput = false
						usedBulkVoice = false
						onStopSpeak()
						// 回到設定畫面並清空選項，準備下一組
						options.clear()
						options.addAll(listOf("", ""))
						chosenOptions = emptyList()
						screen = Screen.SETUP
					}
				)
			}

			// 首次進入選擇畫面前的操作提示對話框（勾「我知道了」則永久不再顯示）
			pendingHintConfirm?.let { confirmed ->
				ChoiceHintDialog(
					onContinue = { dontShowAgain ->
						if (dontShowAgain) repository.dismissChoiceHint()
						pendingHintConfirm = null
						enterChoice(confirmed)
					}
				)
			}

			// 有新版的提示：只在設定畫面（大人在操作）、且沒有其他對話框時顯示
			val update = updateInfo
			if (update != null && screen == Screen.SETUP && pendingHintConfirm == null) {
				UpdateDialog(
					info = update,
					onDownload = {
						Analytics.logUpdateDownloadTap(update.latestVersion, update.currentVersion)
						updateChecker.markPrompted()
						updateInfo = null
						// 用系統的 DownloadManager 下載（不經過 Chrome，見 UpdateDownloader 的說明）
						val message = when (UpdateDownloader.start(context, update.latestVersion)) {
							UpdateDownloader.Result.STARTED -> R.string.toast_update_downloading
							UpdateDownloader.Result.ALREADY_RUNNING -> R.string.toast_update_already_downloading
							UpdateDownloader.Result.BROWSER -> null
							UpdateDownloader.Result.FAILED -> R.string.toast_no_browser
						}
						if (message != null) Toast.makeText(context, message, Toast.LENGTH_LONG).show()
					},
					onLater = {
						updateChecker.markPrompted()
						updateInfo = null
					}
				)
			}
		}
	}
}

/** 有新版本的提示對話框：「下載新版」用 DownloadManager 下載 APK，「稍後再說」24 小時內不再跳。 */
@Composable
private fun UpdateDialog(
	info: UpdateChecker.UpdateInfo,
	onDownload: () -> Unit,
	onLater: () -> Unit,
) {
	val context = LocalContext.current
	AlertDialog(
		onDismissRequest = onLater,
		title = { Text(context.getString(R.string.dialog_update_title)) },
		text = {
			Text(context.getString(R.string.dialog_update_message, info.latestVersion, info.currentVersion))
		},
		confirmButton = {
			TextButton(onClick = onDownload) {
				Text(context.getString(R.string.dialog_update_download))
			}
		},
		dismissButton = {
			TextButton(onClick = onLater) {
				Text(context.getString(R.string.dialog_update_later))
			}
		}
	)
}

/**
 * 首次進入選擇畫面前的操作提示對話框：說明「向左滑過半個螢幕可重新出題」，
 * 含「我知道了」checkbox 與「繼續」按鈕。勾選後由呼叫端持久化、之後不再顯示。
 * 刻意不提供關閉途徑（無 dismiss）：必須按「繼續」才能進入，確保提示至少被看過一次。
 */
@Composable
private fun ChoiceHintDialog(
	onContinue: (dontShowAgain: Boolean) -> Unit
) {
	val context = LocalContext.current
	var dontShowAgain by remember { mutableStateOf(false) }

	AlertDialog(
		onDismissRequest = { },   // 不可由點外部/返回鍵關閉，須按「繼續」
		title = { Text(context.getString(R.string.dialog_choice_hint_title)) },
		text = {
			Column {
				Text(context.getString(R.string.dialog_choice_hint_message))
				Spacer(Modifier.height(16.dp))
				Row(
					verticalAlignment = Alignment.CenterVertically,
					modifier = Modifier.clickable { dontShowAgain = !dontShowAgain }
				) {
					Checkbox(
						checked = dontShowAgain,
						onCheckedChange = { dontShowAgain = it }
					)
					Text(context.getString(R.string.dialog_choice_hint_dont_show))
				}
			}
		},
		confirmButton = {
			TextButton(onClick = { onContinue(dontShowAgain) }) {
				Text(context.getString(R.string.dialog_choice_hint_continue))
			}
		}
	)
}
