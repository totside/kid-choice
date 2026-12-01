package com.abstreamace.kidchoice

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import org.json.JSONArray

/**
 * 常用選項與歷史紀錄的儲存層，使用 SharedPreferences 以 JSON 字串持久化。
 *
 * 兩者都是「成組」的：每一筆都是一整組選項（例如 ["蘋果","香蕉"]）。
 * - 常用選項：使用者收藏的選項組，整組去重，不限數量。
 * - 歷史紀錄：最近使用過的選項組，最多保留 [MAX_HISTORY] 組，最新在最前。
 *
 * 對外以 Compose 的 [SnapshotStateList] 暴露，UI 可直接觀察自動更新；
 * 任何異動都會同步寫回 SharedPreferences。
 */
class OptionRepository(context: Context) {

	companion object {
		private const val PREFS_NAME = "kid_choice_prefs"
		private const val KEY_FAVORITES = "favorites"
		private const val KEY_HISTORY = "history"
		private const val KEY_SHUFFLE = "shuffle_enabled"
		// v2（2026-12-01）：結束手勢從三指點擊改成向左滑，說明文字也改了；換新的 key，
		// 讓之前勾過「不要再顯示」的人再看到一次新說明
		private const val KEY_CHOICE_HINT_DISMISSED = "choice_hint_dismissed_v2"

		/** 歷史紀錄最多保留的組數 */
		const val MAX_HISTORY = 10
	}

	private val prefs = context.applicationContext
		.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

	/**
	 * 是否在進入選擇畫面時隨機排列選項。預設啟用；以 Compose 狀態暴露（UI 自動更新）。
	 * 用後備欄位承載狀態、對外只讀，寫入一律走 [setShuffleEnabled] 以同步持久化。
	 */
	private var shuffleEnabledState by mutableStateOf(prefs.getBoolean(KEY_SHUFFLE, true))
	val shuffleEnabled: Boolean get() = shuffleEnabledState

	/** 設定「隨機排列」開關並立即持久化。 */
	fun setShuffleEnabled(enabled: Boolean) {
		shuffleEnabledState = enabled
		prefs.edit().putBoolean(KEY_SHUFFLE, enabled).apply()
	}

	/**
	 * 進入選擇畫面前的「向左滑結束」操作提示是否已被使用者勾「我知道了」而永久關閉。
	 * 預設 false（首次會顯示提示對話框）；以 Compose 狀態暴露供 UI 觀察。
	 */
	private var choiceHintDismissedState by mutableStateOf(
		prefs.getBoolean(KEY_CHOICE_HINT_DISMISSED, false)
	)
	val choiceHintDismissed: Boolean get() = choiceHintDismissedState

	/** 標記操作提示已永久關閉並立即持久化（之後不再顯示）。 */
	fun dismissChoiceHint() {
		choiceHintDismissedState = true
		prefs.edit().putBoolean(KEY_CHOICE_HINT_DISMISSED, true).apply()
	}

	/** 常用選項（每筆是一組選項） */
	val favorites: SnapshotStateList<List<String>> = mutableStateListOf<List<String>>().apply {
		addAll(readGroups(KEY_FAVORITES))
	}

	/** 歷史紀錄（每筆是一組選項，最新在最前） */
	val history: SnapshotStateList<List<String>> = mutableStateListOf<List<String>>().apply {
		addAll(readGroups(KEY_HISTORY))
	}

	/**
	 * 把一組選項加入常用；內容完全相同的組已存在則不重複加入。
	 * 回傳是否實際新增。
	 */
	fun addFavorite(group: List<String>): Boolean {
		val cleaned = group.map { it.trim() }.filter { it.isNotEmpty() }
		if (cleaned.isEmpty() || favorites.contains(cleaned)) return false
		favorites.add(cleaned)
		persist(KEY_FAVORITES, favorites)
		return true
	}

	/** 移除一筆常用選項組。 */
	fun removeFavorite(group: List<String>) {
		if (favorites.remove(group)) {
			persist(KEY_FAVORITES, favorites)
		}
	}

	/**
	 * 記錄一組已使用的選項到歷史。
	 * 若內容完全相同的組已存在則移到最前（不重複），並維持最多 [MAX_HISTORY] 組。
	 */
	fun recordHistory(group: List<String>) {
		val cleaned = group.map { it.trim() }.filter { it.isNotEmpty() }
		if (cleaned.isEmpty()) return
		history.removeAll { it == cleaned }
		history.add(0, cleaned)
		while (history.size > MAX_HISTORY) {
			history.removeAt(history.lastIndex)
		}
		persist(KEY_HISTORY, history)
	}

	/** 清除全部歷史紀錄。 */
	fun clearHistory() {
		history.clear()
		persist(KEY_HISTORY, history)
	}

	// --- 持久化輔助 ---

	/** 將「成組清單」寫回 SharedPreferences（JSON 巢狀陣列）。 */
	private fun persist(key: String, groups: List<List<String>>) {
		val json = JSONArray()
		groups.forEach { group ->
			val inner = JSONArray()
			group.forEach { inner.put(it) }
			json.put(inner)
		}
		prefs.edit().putString(key, json.toString()).apply()
	}

	/** 從 SharedPreferences 讀出「成組清單」。 */
	private fun readGroups(key: String): List<List<String>> {
		val raw = prefs.getString(key, null) ?: return emptyList()
		return runCatching {
			val arr = JSONArray(raw)
			(0 until arr.length()).map { i ->
				val inner = arr.getJSONArray(i)
				(0 until inner.length()).map { inner.getString(it) }
			}
		}.getOrDefault(emptyList())
	}
}
