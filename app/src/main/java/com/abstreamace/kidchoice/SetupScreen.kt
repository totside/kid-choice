package com.abstreamace.kidchoice

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.abstreamace.kidchoice.analytics.OptionSource
import kotlinx.coroutines.launch

// 選項數量上下限沿用共用常數（定義於 KidChoiceApp.kt）
private const val MAX_OPTIONS = MAX_CHOICE_OPTIONS
private const val MIN_OPTIONS = MIN_CHOICE_OPTIONS

/** 把一組選項組成顯示用的摘要文字，例如「蘋果、香蕉、橘子」 */
private fun groupSummary(group: List<String>): String = group.joinToString("、")

/**
 * 設定畫面：以三個分頁讓大人準備選項，底部固定「開始選擇」按鈕。
 * - 手動輸入：輸入 2～4 個選項（支援語音），可把整組加入常用
 * - 常用選項：點選整組套用、可刪除（對話框確認）
 * - 歷史紀錄：最近使用過的選項組，點選套用、可清除
 *
 * 底部「開始選擇」一律使用「手動輸入」分頁的內容。
 *
 * @param onApplyGroup 從常用／歷史點選一組時，用該組整批取代手動輸入內容。
 */
@Composable
fun SetupScreen(
	engineState: KidChoiceApplication.EngineState,
	options: SnapshotStateList<String>,
	repository: OptionRepository,
	onStartVoice: (index: Int) -> Unit,
	onStartBulkVoice: () -> Unit,
	updateAvailable: Boolean,
	onUpdateClick: () -> Unit,
	onApplyGroup: (List<String>, OptionSource) -> Unit,
	onStart: (List<String>) -> Unit
) {
	val context = LocalContext.current
	var selectedTab by remember { mutableIntStateOf(0) }

	val tabTitles = listOf(
		context.getString(R.string.tab_manual),
		context.getString(R.string.tab_favorites),
		context.getString(R.string.tab_history)
	)

	// 點選常用／歷史的一組：套用後切回手動輸入分頁（來源記下來給匿名使用數據用）
	val applyAndSwitch: (List<String>, OptionSource) -> Unit = { group, source ->
		onApplyGroup(group, source)
		selectedTab = 0
	}

	// 「送出時把這組加入常用」的一次性勾選（不持久化，送出後自動取消）
	var addToFavorites by remember { mutableStateOf(false) }

	// 送出表單（進入選擇畫面）：「開始選擇」與最後一格鍵盤「完成」鍵共用。
	// 去空白去空項、驗證數量；勾了「加入常用」則先持久化（不另跳 Toast）；啟用隨機排列則先洗牌。
	val submit: () -> Unit = {
		val confirmed = options.map { it.trim() }.filter { it.isNotEmpty() }
		if (confirmed.size < MIN_OPTIONS) {
			Toast.makeText(context, R.string.toast_need_two, Toast.LENGTH_SHORT).show()
		} else {
			if (addToFavorites) {
				repository.addFavorite(confirmed)   // 重複則 addFavorite 內部自行略過
				addToFavorites = false
			}
			onStart(if (repository.shuffleEnabled) confirmed.shuffled() else confirmed)
		}
	}

	// 鍵盤彈出時讓內容可上移避開（imePadding）；TabRow 固定，其餘（含 footer）由各分頁自行捲動。
	Scaffold(
		modifier = Modifier.imePadding()
	) { innerPadding ->
		Column(
			modifier = Modifier
				.fillMaxSize()
				.padding(innerPadding)
		) {
			TabRow(selectedTabIndex = selectedTab) {
				tabTitles.forEachIndexed { index, title ->
					Tab(
						selected = selectedTab == index,
						onClick = { selectedTab = index },
						text = { Text(title) }
					)
				}
			}

			when (selectedTab) {
				0 -> ManualInputTab(
					engineState = engineState,
					options = options,
					repository = repository,
					shuffleEnabled = repository.shuffleEnabled,
					onShuffleChange = { repository.setShuffleEnabled(it) },
					addToFavorites = addToFavorites,
					onAddToFavoritesChange = { addToFavorites = it },
					onStartVoice = onStartVoice,
					onStartBulkVoice = onStartBulkVoice,
					updateAvailable = updateAvailable,
					onUpdateClick = onUpdateClick,
					onImeDone = submit,
					onStart = submit
				)
				1 -> FavoritesTab(
					repository = repository,
					onApply = { applyAndSwitch(it, OptionSource.FAVORITES) }
				)
				2 -> HistoryTab(
					repository = repository,
					onApply = { applyAndSwitch(it, OptionSource.HISTORY) }
				)
			}
		}
	}
}

/**
 * 「一口氣唸全部」按鈕 + 右側問號圖示。用法說明放在問號的 tooltip（點按或長按顯示），
 * 不再以常駐文字佔版面。
 * 有新版時最右邊多一個帶紅點的更新圖示，按了開更新對話框（設定畫面沒有其他固定位置可放）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BulkVoiceRow(
	onStartBulkVoice: () -> Unit,
	updateAvailable: Boolean,
	onUpdateClick: () -> Unit,
) {
	val context = LocalContext.current
	val tooltipState = rememberTooltipState()
	val scope = rememberCoroutineScope()

	Row(verticalAlignment = Alignment.CenterVertically) {
		Button(onClick = onStartBulkVoice) {
			Icon(Icons.Filled.Mic, contentDescription = null)
			Spacer(Modifier.width(8.dp))
			Text(context.getString(R.string.btn_bulk_voice))
		}
		Spacer(Modifier.width(4.dp))
		TooltipBox(
			positionProvider = TooltipDefaults.rememberPlainTooltipPositionProvider(),
			tooltip = { PlainTooltip { Text(context.getString(R.string.hint_bulk_voice)) } },
			state = tooltipState
		) {
			// 點圖示也能叫出 tooltip（長按為預設行為，這裡補上點按）
			IconButton(onClick = { scope.launch { tooltipState.show() } }) {
				Icon(
					imageVector = Icons.AutoMirrored.Outlined.HelpOutline,
					contentDescription = context.getString(R.string.hint_bulk_voice)
				)
			}
		}
		if (updateAvailable) {
			IconButton(onClick = onUpdateClick) {
				BadgedBox(badge = { Badge() }) {
					Icon(
						imageVector = Icons.Filled.SystemUpdate,
						contentDescription = context.getString(R.string.btn_update)
					)
				}
			}
		}
	}
}

/** 一列「checkbox + 文字」的開關，點整列皆可切換 */
@Composable
private fun LabeledCheckbox(
	checked: Boolean,
	onCheckedChange: (Boolean) -> Unit,
	label: String
) {
	Row(
		verticalAlignment = Alignment.CenterVertically,
		modifier = Modifier
			.clickable { onCheckedChange(!checked) }
			.padding(vertical = 4.dp)
	) {
		Checkbox(checked = checked, onCheckedChange = onCheckedChange)
		Text(text = label, fontSize = 16.sp)
	}
}

/** 分頁一：手動輸入選項（含語音、新增/刪除）+ 底部隨機/加入常用開關與「開始選擇」 */
@Composable
private fun ManualInputTab(
	engineState: KidChoiceApplication.EngineState,
	options: SnapshotStateList<String>,
	repository: OptionRepository,
	shuffleEnabled: Boolean,
	onShuffleChange: (Boolean) -> Unit,
	addToFavorites: Boolean,
	onAddToFavoritesChange: (Boolean) -> Unit,
	onStartVoice: (index: Int) -> Unit,
	onStartBulkVoice: () -> Unit,
	updateAvailable: Boolean,
	onUpdateClick: () -> Unit,
	onImeDone: () -> Unit,
	onStart: () -> Unit
) {
	val context = LocalContext.current

	// 用 BoxWithConstraints 取得可用高度，讓內層捲動 Column 的最小高度＝一個視窗高：
	// 內容不滿時 Column 仍填滿視窗，中段的 weight Spacer 才有空間把 footer 撐到底；
	// 內容變多（或鍵盤擠壓）時 Column 超過視窗高、整體可捲，Spacer 自然收為 0。
	BoxWithConstraints(
		modifier = Modifier
			.fillMaxSize()
			// 預留導覽列空間，避免捲到底時「開始選擇」被系統導覽列遮住
			.navigationBarsPadding()
	) {
		val availableHeight = maxHeight
		Column(
			modifier = Modifier
				.fillMaxWidth()
				.verticalScroll(rememberScrollState())
				.heightIn(min = availableHeight)
				.padding(horizontal = 24.dp, vertical = 16.dp),
			horizontalAlignment = Alignment.CenterHorizontally
		) {
		// 一口氣唸全部：整段語音、用停頓分隔各選項，辨識完整組取代下方欄位。
		// 用法說明改放在右側問號圖示的 tooltip，不再常駐佔版面。
		BulkVoiceRow(
			onStartBulkVoice = onStartBulkVoice,
			updateAvailable = updateAvailable,
			onUpdateClick = onUpdateClick,
		)
		Spacer(Modifier.height(16.dp))

		// 各選項輸入列
		options.forEachIndexed { index, value ->
			Row(
				modifier = Modifier
					.fillMaxWidth()
					.padding(vertical = 6.dp),
				verticalAlignment = Alignment.CenterVertically
			) {
				// 語音輸入按鈕（置於輸入框左邊）
				IconButton(onClick = { onStartVoice(index) }) {
					Icon(
						imageVector = Icons.Filled.Mic,
						contentDescription = context.getString(R.string.btn_voice)
					)
				}

				Spacer(Modifier.width(8.dp))

				// 最後一格鍵盤顯示「完成」並等同送出表單；其餘格顯示「下一步」跳下一格
				val isLast = index == options.lastIndex
				OutlinedTextField(
					value = value,
					onValueChange = { options[index] = it },
					modifier = Modifier.weight(1f),
					singleLine = true,
					label = { Text(context.getString(R.string.hint_option, index + 1)) },
					keyboardOptions = KeyboardOptions(
						imeAction = if (isLast) ImeAction.Done else ImeAction.Next
					),
					keyboardActions = KeyboardActions(
						onDone = { onImeDone() }
					),
					// 移除/清除按鈕置於輸入框內部右邊：
					// - 超過 MIN_OPTIONS 個：X 移除整列。
					// - 剛好 MIN_OPTIONS 個但此欄有文字：X 改為清空此欄文字（不刪列）。
					// - 剛好 MIN_OPTIONS 個且此欄為空：不顯示。
					trailingIcon = when {
						options.size > MIN_OPTIONS -> {
							{
								IconButton(onClick = { options.removeAt(index) }) {
									Icon(
										imageVector = Icons.Filled.Clear,
										contentDescription = context.getString(R.string.btn_remove_option)
									)
								}
							}
						}

						value.isNotEmpty() -> {
							{
								IconButton(onClick = { options[index] = "" }) {
									Icon(
										imageVector = Icons.Filled.Clear,
										contentDescription = context.getString(R.string.btn_clear_option)
									)
								}
							}
						}

						else -> null
					}
				)
			}
		}

		Spacer(Modifier.height(12.dp))

		// 新增選項（最多 MAX_OPTIONS 個）
		if (options.size < MAX_OPTIONS) {
			OutlinedButton(onClick = { options.add("") }) {
				Icon(Icons.Filled.Add, contentDescription = null)
				Spacer(Modifier.width(4.dp))
				Text(context.getString(R.string.btn_add_option))
			}
		}

		// 自動填補剩餘可用空間：內容不滿時把 footer 推到底（「開始選擇」置底）；
		// 內容滿（含鍵盤擠壓）時此 Spacer 收為 0，整體改為捲動。至少保留 20dp 間距。
		Spacer(
			Modifier
				.heightIn(min = 20.dp)
				.weight(1f)
		)

		// footer：兩個開關橫向並排（隨機排列＝持久偏好；加入常用＝一次性，送出時生效）＋「開始選擇」。
		// 隨內容一起捲動（不再釘底）。
		Row(
			horizontalArrangement = Arrangement.spacedBy(16.dp),
			verticalAlignment = Alignment.CenterVertically
		) {
			LabeledCheckbox(
				checked = shuffleEnabled,
				onCheckedChange = onShuffleChange,
				label = context.getString(R.string.label_shuffle)
			)
			LabeledCheckbox(
				checked = addToFavorites,
				onCheckedChange = onAddToFavoritesChange,
				label = context.getString(R.string.label_add_favorite)
			)
		}

		Spacer(Modifier.height(12.dp))

		Button(
			onClick = onStart,
			enabled = engineState is KidChoiceApplication.EngineState.Ready
		) {
			Text(
				text = when (engineState) {
					is KidChoiceApplication.EngineState.Ready -> context.getString(R.string.btn_start)
					is KidChoiceApplication.EngineState.Loading -> context.getString(R.string.btn_start_loading)
					is KidChoiceApplication.EngineState.Error -> context.getString(R.string.btn_start_error)
				},
				fontSize = 20.sp,
				modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp)
			)
		}
		}
	}
}

/** 分頁二：常用選項清單（點選整組套用、可刪除並確認） */
@Composable
private fun FavoritesTab(
	repository: OptionRepository,
	onApply: (List<String>) -> Unit
) {
	val context = LocalContext.current
	val favorites = repository.favorites

	// 等待刪除確認的常用組；非 null 時顯示對話框
	var pendingDelete by remember { mutableStateOf<List<String>?>(null) }

	if (favorites.isEmpty()) {
		EmptyHint(context.getString(R.string.empty_favorites))
		return
	}

	LazyColumn(
		modifier = Modifier
			.fillMaxSize()
			.padding(horizontal = 16.dp, vertical = 8.dp),
		verticalArrangement = Arrangement.spacedBy(8.dp)
	) {
		items(favorites.toList()) { group ->
			GroupCard(
				summary = groupSummary(group),
				onClick = { onApply(group) },
				trailing = {
					IconButton(onClick = { pendingDelete = group }) {
						Icon(
							imageVector = Icons.Filled.Delete,
							contentDescription = context.getString(R.string.btn_delete)
						)
					}
				}
			)
		}
	}

	// 刪除確認對話框
	pendingDelete?.let { group ->
		AlertDialog(
			onDismissRequest = { pendingDelete = null },
			title = { Text(context.getString(R.string.dialog_delete_favorite_title)) },
			text = {
				Text(context.getString(R.string.dialog_delete_favorite_message, groupSummary(group)))
			},
			confirmButton = {
				TextButton(onClick = {
					repository.removeFavorite(group)
					pendingDelete = null
				}) {
					Text(context.getString(R.string.btn_delete))
				}
			},
			dismissButton = {
				TextButton(onClick = { pendingDelete = null }) {
					Text(context.getString(R.string.btn_cancel))
				}
			}
		)
	}
}

/** 分頁三：歷史紀錄清單（點選整組套用、可清除全部並確認） */
@Composable
private fun HistoryTab(
	repository: OptionRepository,
	onApply: (List<String>) -> Unit
) {
	val context = LocalContext.current
	val history = repository.history

	var showClearDialog by remember { mutableStateOf(false) }

	if (history.isEmpty()) {
		EmptyHint(context.getString(R.string.empty_history))
		return
	}

	Column(modifier = Modifier.fillMaxSize()) {
		LazyColumn(
			modifier = Modifier
				.weight(1f)
				.padding(horizontal = 16.dp, vertical = 8.dp),
			verticalArrangement = Arrangement.spacedBy(8.dp)
		) {
			itemsIndexed(history.toList()) { _, group ->
				GroupCard(
					summary = groupSummary(group),
					onClick = { onApply(group) },
					trailing = null
				)
			}
		}

		// 清除歷史按鈕
		OutlinedButton(
			onClick = { showClearDialog = true },
			modifier = Modifier
				.align(Alignment.CenterHorizontally)
				.padding(vertical = 8.dp)
		) {
			Icon(Icons.Filled.Delete, contentDescription = null)
			Spacer(Modifier.width(4.dp))
			Text(context.getString(R.string.btn_clear_history))
		}
	}

	if (showClearDialog) {
		AlertDialog(
			onDismissRequest = { showClearDialog = false },
			title = { Text(context.getString(R.string.dialog_clear_history_title)) },
			text = { Text(context.getString(R.string.dialog_clear_history_message)) },
			confirmButton = {
				TextButton(onClick = {
					repository.clearHistory()
					showClearDialog = false
				}) {
					Text(context.getString(R.string.btn_clear))
				}
			},
			dismissButton = {
				TextButton(onClick = { showClearDialog = false }) {
					Text(context.getString(R.string.btn_cancel))
				}
			}
		)
	}
}

/** 顯示一組選項的卡片，可點選套用，右側可選擇性放置動作按鈕 */
@Composable
private fun GroupCard(
	summary: String,
	onClick: () -> Unit,
	trailing: (@Composable () -> Unit)?
) {
	Card(
		modifier = Modifier
			.fillMaxWidth()
			.clickable(onClick = onClick)
	) {
		Row(
			modifier = Modifier
				.fillMaxWidth()
				.padding(start = 16.dp, top = 4.dp, bottom = 4.dp, end = 4.dp),
			verticalAlignment = Alignment.CenterVertically
		) {
			Text(
				text = summary,
				fontSize = 18.sp,
				fontWeight = FontWeight.Medium,
				modifier = Modifier
					.weight(1f)
					.padding(vertical = 12.dp)
			)
			if (trailing != null) {
				trailing()
			}
		}
	}
}

/** 空清單時的置中提示文字 */
@Composable
private fun EmptyHint(message: String) {
	Box(
		modifier = Modifier
			.fillMaxSize()
			.padding(32.dp),
		contentAlignment = Alignment.Center
	) {
		Text(
			text = message,
			fontSize = 16.sp,
			color = MaterialTheme.colorScheme.onSurface
		)
	}
}
