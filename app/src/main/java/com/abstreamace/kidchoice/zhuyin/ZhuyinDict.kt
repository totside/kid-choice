package com.abstreamace.kidchoice.zhuyin

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** 單一中文字及其注音；非中文字的 [zhuyin] 為空字串 */
data class ZhuyinChar(val char: String, val zhuyin: String)

/**
 * 原生注音引擎：載入 assets 的 zhuyin-tw-data 資料庫，做斷詞 + 查表 + 變調。
 * 取代原本以 WebView 執行 pinyin-pro 的方案。
 *
 * 資料為消費端精簡版（由 zhuyin-tw-data 的 emit-compact.js 派生）。
 * 格式見 zhuyin-tw-data 專案的 SCHEMA.md：
 * - characters.json：字 → {std, folk?}（只含 primary 讀音，破音其他讀音不收）
 * - words.json：詞 → {} 或 {std?, folk?}（空物件表讀音可由字本調+規則推算；
 *   詞庫已移除「拿掉後引擎重切仍能得到相同 std/folk」的詞）
 */
class ZhuyinDict private constructor(
	private val characters: Map<String, CharEntry>,
	private val words: Map<String, WordEntry>,
	private val maxWordLen: Int,
) {
	/** 字條：std 為標準音，folk 為台灣俗讀（選填，無則跟隨 std） */
	data class CharEntry(val std: String, val folk: String?)

	/**
	 * 詞條：std/folk 為逐字注音陣列；皆為 null 代表「讀音可由字本調 + 規則推算」。
	 * sandhi=false 表示此詞的讀音為「實際音」，不再參與三聲連讀變調（如「喔喲」ㄛˇㄧㄡˇ）。
	 */
	data class WordEntry(val std: List<String>?, val folk: List<String>?, val sandhi: Boolean = true)

	/**
	 * 計算一段文字的逐字注音。
	 * @param preferFolk 是否優先使用台灣俗讀音（folk），缺則退回標準音（std）。
	 */
	fun annotate(text: String, preferFolk: Boolean = true): List<ZhuyinChar> {
		if (text.isEmpty()) return emptyList()
		val chars = toCharList(text)

		// 1) 全段最長詞優先斷詞:對整段掃描所有可能詞、選最長者鎖定,
		//    鎖定段左右兩側分別遞迴。同長時取最左。語言學上比「左到右最長匹配」更合直覺,
		//    例「這條子午線」會切成「這|條|子午線」而不是「這|條子|午|線」。
		data class Segment(val start: Int, val len: Int, val match: WordMatch?)
		val segments = ArrayList<Segment>()
		fun segment(lo: Int, hi: Int) {
			if (lo >= hi) return
			var bestStart = -1
			var bestLen = 0
			var bestMatch: WordMatch? = null
			for (s in lo until hi) {
				val maxLen = minOf(maxWordLen, hi - s)
				for (eLen in maxLen downTo 2) {
					if (eLen <= bestLen) break
					val m = matchWordAt(chars, s, eLen, preferFolk) ?: continue
					bestStart = s
					bestLen = eLen
					bestMatch = m
					break // 此起點已找到最長,不必再縮
				}
			}
			if (bestStart < 0) {
				for (p in lo until hi) segments.add(Segment(p, 1, null))
				return
			}
			segment(lo, bestStart)
			segments.add(Segment(bestStart, bestLen, bestMatch))
			segment(bestStart + bestLen, hi)
		}
		segment(0, chars.size)

		// 攤平為逐字本調音節(含 wordId / fromWordStd / noSandhi 標記)
		val syllables = ArrayList<Sandhi.Syllable>(chars.size)
		var nextWordId = 0
		for (seg in segments) {
			val m = seg.match
			if (m != null) {
				val wid = nextWordId++
				for ((idx, ch) in m.chars.withIndex()) {
					syllables.add(Sandhi.Syllable(ch, m.readings[idx], wid, m.fromWordStd, m.noSandhi))
				}
			} else {
				val ch = chars[seg.start]
				syllables.add(Sandhi.Syllable(ch, charReading(ch, preferFolk), nextWordId++, false, false))
			}
		}

		// 2) 套規則性變調（詞邊界決定三聲連讀作用域；noSandhi 音節跳過）
		val toned = Sandhi.apply(syllables)
		return toned.map { ZhuyinChar(it.char, it.zhuyin) }
	}

	/** 斷詞命中的結果：詞的逐字、對應逐字注音、是否來自詞表 std/folk、是否明文宣告不變調 */
	private class WordMatch(
		val chars: List<String>,
		val readings: List<String>,
		val fromWordStd: Boolean,
		val noSandhi: Boolean,
	)

	/**
	 * 嘗試在 [start] 起取 [len] 字組詞。命中且該詞有 std/folk → 用詞的逐字注音(fromWordStd=true);
	 * 命中但為空物件(可推算) → 用各字本調(fromWordStd=false、交給後續變調規則)。
	 * 未命中回傳 null。供全段最長詞優先斷詞使用(掃所有起點)。
	 */
	private fun matchWordAt(chars: List<String>, start: Int, len: Int, preferFolk: Boolean): WordMatch? {
		val sub = buildString { for (k in 0 until len) append(chars[start + k]) }
		val entry = words[sub] ?: return null
		val segChars = (0 until len).map { chars[start + it] }
		val (readings, fromStd) = wordReadings(entry, segChars, preferFolk)
		return WordMatch(segChars, readings, fromStd, !entry.sandhi)
	}

	/**
	 * 空物件 {} 詞的逐字讀音：每個位置先找「含該位置的最長子詞」的 std/folk，沒有才退回字本調。
	 * 移植自 zhuyin 專案 src/engine.js 的 {} fallback（2026-11-29 補上；之前直接用各字本調，
	 * 例如「一團和氣」的「和」會讀成字的 primary ㄏㄢˋ，而不是子詞「和氣」的 ㄏㄜˊ。
	 * 當時的精簡詞庫中有 4667 個 {} 詞因此讀音不同）。
	 * 掃描順序與 JS 版相同：起點 s 由左到右，終點由長到短（不含整詞本身），每個起點只取最長的一個子詞，
	 * 已經填過的位置不覆蓋。子詞讀音取法也與 JS 版相同：folk 模式且子詞有 folk 用 folk，否則 std；
	 * 長度不符或沒有讀音的子詞略過。
	 */
	private fun inferableReadings(segChars: List<String>, preferFolk: Boolean): List<String> {
		val n = segChars.size
		val seg = arrayOfNulls<String>(n)
		for (s in 0 until n) {
			for (l in n downTo s + 2) {
				if (l - s == n) continue // 整詞本身（就是目前這個 {}）跳過
				val subEntry = words[buildString { for (k in s until l) append(segChars[k]) }] ?: continue
				val subReading = if (preferFolk && subEntry.folk != null) subEntry.folk else subEntry.std
				if (subReading == null || subReading.size != l - s) continue
				for (k in s until l) if (seg[k] == null) seg[k] = subReading[k - s]
				break // 此起點已找到最長，不必再縮
			}
		}
		return (0 until n).map { seg[it] ?: charReading(segChars[it], preferFolk) }
	}

	/**
	 * 取詞的逐字注音。回傳值 [Pair] 第二項表示是否來自詞表 std/folk
	 * （false 代表「空物件 {} 退回字本調」，需參與後續變調）。
	 * 優先 folk，缺則 std。
	 */
	private fun wordReadings(
		entry: WordEntry,
		segChars: List<String>,
		preferFolk: Boolean,
	): Pair<List<String>, Boolean> {
		val chosen = when {
			preferFolk && entry.folk != null -> entry.folk
			entry.std != null -> entry.std
			!preferFolk && entry.folk != null -> entry.folk
			else -> null
		}
		if (chosen != null && chosen.size == segChars.size) return chosen to true
		// 空物件或長度不符：先找子詞讀音、再退回各字本調（子詞讀音不視為定案，仍參與變調，同 JS 版）
		return inferableReadings(segChars, preferFolk) to false
	}

	/** 取單字的讀音；preferFolk 模式下若有 folk 欄則用 folk、否則 std。非中文字回傳空字串。 */
	private fun charReading(ch: String, preferFolk: Boolean): String {
		val e = characters[ch] ?: return ""
		return if (preferFolk && e.folk != null) e.folk else e.std
	}

	companion object {
		/** 從 assets 載入資料庫（IO 執行緒） */
		suspend fun load(context: Context): ZhuyinDict = withContext(Dispatchers.IO) {
			val am = context.applicationContext.assets
			val charsJson = am.open("zhuyin-data/characters.json")
				.bufferedReader().use { it.readText() }
			val wordsJson = am.open("zhuyin-data/words.json")
				.bufferedReader().use { it.readText() }

			val characters = parseCharacters(JSONObject(charsJson))
			val (words, maxLen) = parseWords(JSONObject(wordsJson))
			ZhuyinDict(characters, words, maxLen)
		}

		private fun parseCharacters(obj: JSONObject): Map<String, CharEntry> {
			val map = HashMap<String, CharEntry>(obj.length())
			val keys = obj.keys()
			while (keys.hasNext()) {
				val k = keys.next()
				val o = obj.getJSONObject(k)
				map[k] = CharEntry(
					std = o.getString("std"),
					folk = if (o.has("folk")) o.getString("folk") else null,
				)
			}
			return map
		}

		private fun parseWords(obj: JSONObject): Pair<Map<String, WordEntry>, Int> {
			val map = HashMap<String, WordEntry>(obj.length())
			var maxLen = 2
			val keys = obj.keys()
			while (keys.hasNext()) {
				val k = keys.next()
				val o = obj.getJSONObject(k)
				map[k] = WordEntry(
					std = if (o.has("std")) toStringList(o.getJSONArray("std")) else null,
					folk = if (o.has("folk")) toStringList(o.getJSONArray("folk")) else null,
					sandhi = if (o.has("sandhi")) o.getBoolean("sandhi") else true,
				)
				val len = toCharList(k).size
				if (len > maxLen) maxLen = len
			}
			return map to maxLen
		}

		private fun toStringList(arr: JSONArray): List<String> =
			(0 until arr.length()).map { arr.getString(it) }

		/** 以 code point 切分，正確處理罕用字（可能是 surrogate pair） */
		private fun toCharList(s: String): List<String> {
			val out = ArrayList<String>(s.length)
			var i = 0
			while (i < s.length) {
				val cp = s.codePointAt(i)
				val count = Character.charCount(cp)
				out.add(s.substring(i, i + count))
				i += count
			}
			return out
		}
	}
}
