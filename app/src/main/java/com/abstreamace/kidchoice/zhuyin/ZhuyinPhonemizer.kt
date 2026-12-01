package com.abstreamace.kidchoice.zhuyin

import java.io.File

/**
 * 把 zhuyin 的逐字注音轉成 MeloTTS 模型吃的「音素 id + 聲調 id」序列。
 *
 * 對應訓練端的 chinese_zhuyin.py：注音 →（注音→拼音+聲調數字，零聲母/罕見音節規則）
 * → 查 opencpop（拼音→音素）→ 查 tokens.txt（音素字串→id）。
 * 端上與訓練端用同一套轉換，確保音素一致。
 *
 * 標點：當成音素 token（聲調 0），與 MeloTTS 訓練一致。
 * 首尾固定加 "_"（id/tone 0），與 chinese_mix.g2p 一致。
 */
class ZhuyinPhonemizer(
	tokensPath: String,
	opencpopPath: String,
	lexiconEnPath: String,
) {
	data class Result(val phones: List<String>, val tones: List<Int>)

	// 音素字串 -> token id
	private val tokenToId: Map<String, Int> =
		File(tokensPath).readLines().mapNotNull {
			val p = it.split(" ")
			if (p.size >= 2) p[0] to p[1].toInt() else null
		}.toMap()

	// 拼音音節 -> 音素序列（opencpop）
	private val pinyinToSymbol: Map<String, List<String>> =
		File(opencpopPath).readLines().mapNotNull {
			val p = it.split("\t")
			if (p.size >= 2) p[0] to p[1].trim().split(" ") else null
		}.toMap() + EXTRA_PINYIN_SYMBOL

	// 英文詞（小寫）-> (音素序列, 聲調序列)。格式：詞 音素... | 聲調...
	private val enLexicon: Map<String, Pair<List<String>, List<Int>>> =
		File(lexiconEnPath).readLines().mapNotNull { line ->
			val barIdx = line.indexOf(" | ")
			if (barIdx < 0) return@mapNotNull null
			val left = line.substring(0, barIdx).split(" ")
			val right = line.substring(barIdx + 3).trim().split(" ")
			if (left.size < 2) return@mapNotNull null
			val word = left[0]
			val phones = left.subList(1, left.size)
			val tones = right.mapNotNull { it.toIntOrNull() }
			if (phones.size != tones.size) return@mapNotNull null
			word to (phones to tones)
		}.toMap()

	/**
	 * @param readings zhuyin annotate 的逐字注音（含變調；非漢字為空字串）
	 * @param chars    對應的字（與 readings 等長），用來判斷標點
	 * @return 音素 id + 聲調 id（已含首尾 _），轉不出的字略過
	 */
	fun toTokenIds(chars: List<String>, readings: List<String>): Pair<LongArray, LongArray> {
		val phones = ArrayList<String>()
		val tones = ArrayList<Int>()
		phones.add("_"); tones.add(0)

		var i = 0
		while (i < chars.size) {
			val ch = chars[i]
			val zhuyin = readings.getOrNull(i) ?: ""

			// 英文字母：把連續的英文字母（注音為空）組回單字，查英文詞表
			if (ch.length == 1 && ch[0].isAsciiLetter()) {
				val sb = StringBuilder()
				var j = i
				while (j < chars.size && chars[j].length == 1 && chars[j][0].isAsciiLetter()) {
					sb.append(chars[j]); j++
				}
				appendEnglishWord(sb.toString().lowercase(), phones, tones)
				i = j
				continue
			}

			// 標點：先正規化（全形→半形，如「，」→","），再當音素 token（聲調 0）
			val punct = PUNCT_NORMALIZE[ch] ?: if (ch in PUNCTUATION) ch else null
			if (punct != null) {
				phones.add(punct); tones.add(0)
			} else if (zhuyin.isNotEmpty()) {
				val pt = zhuyinToPinyinTone(zhuyin)
				val symbols = pt?.let { pinyinToSymbol[it.first] }
				if (pt != null && symbols != null) {
					for (s in symbols) {
						phones.add(s); tones.add(pt.second)
					}
				}
			}
			i++
		}

		phones.add("_"); tones.add(0)

		// 轉成 id（音素字串 -> tokens.txt id）；查不到的音素以 UNK 代（理論上不會發生）
		val tokenIds = LongArray(phones.size) { (tokenToId[phones[it]] ?: tokenToId["UNK"] ?: 0).toLong() }
		val toneIds = LongArray(tones.size) { tones[it].toLong() }
		return tokenIds to toneIds
	}

	private fun Char.isAsciiLetter() = this in 'a'..'z' || this in 'A'..'Z'

	/**
	 * 英文單字 → 音素+聲調，加進 phones/tones。
	 * 先查整詞 enLexicon；查不到（專有名詞如 melotts/iphone）則 fallback 逐字母拼讀
	 * （像唸縮寫 M-E-L-O...），單字母音同樣查 enLexicon。
	 */
	private fun appendEnglishWord(word: String, phones: ArrayList<String>, tones: ArrayList<Int>) {
		val entry = enLexicon[word]
		if (entry != null) {
			for (k in entry.first.indices) {
				phones.add(entry.first[k]); tones.add(entry.second[k])
			}
			return
		}
		// fallback：逐字母拼讀（唸字母名，像唸縮寫）
		for (c in word) {
			// 優先用「字母名」覆寫：lexicon 的單字母 entry 多半就是字母名，唯獨 "a" 收的是
			// 冠詞音 ah(/ə/)，逐字母拼讀要的是字母名 ey(/eɪ/「欸」)，故覆寫。其他字母無此歧義。
			val letter = LETTER_NAME_OVERRIDE[c.toString()] ?: enLexicon[c.toString()] ?: continue
			for (k in letter.first.indices) {
				phones.add(letter.first[k]); tones.add(letter.second[k])
			}
		}
	}

	/** 單一注音（含聲調符號）→ (拼音音節, 聲調數字 1-5)。轉不出回 null。 */
	private fun zhuyinToPinyinTone(zhuyin: String): Pair<String, Int>? {
		if (zhuyin.isEmpty()) return null
		val last = zhuyin.last()
		val tone: Int
		val bare: String
		if (last in TONE_MARKS) {
			tone = TONE_MARKS.getValue(last)
			bare = zhuyin.dropLast(1)
		} else {
			tone = 1
			bare = zhuyin
		}
		if (bare.isEmpty()) return null

		// 整體認讀：單一聲母（ㄓㄔㄕㄖㄗㄘㄙ）
		if (bare.length == 1 && bare[0] in INITIALS) {
			val init = INITIALS.getValue(bare[0])
			return (ZERO_FINAL_SYLLABLE[init] ?: init) to tone
		}

		var init = ""
		var rest = bare
		if (bare[0] in INITIALS) {
			init = INITIALS.getValue(bare[0])
			rest = bare.substring(1)
		}
		val fin = FINALS[rest] ?: return null
		val pinyin = if (init.isEmpty()) (ZERO_INITIAL[fin] ?: fin) else init + fin
		return pinyin to tone
	}

	companion object {
		// 逐字母拼讀（fallback）時的字母名音素覆寫，蓋過 enLexicon 的歧義 entry。
		// 目前只有 "a"：lexicon 收冠詞音 ah(/ə/)，但字母名 A 唸 ey(/eɪ/「欸」，如 API→欸-P-I）。
		// tone 9 比照其他單母音字母名（e=iy|9、i=ay|9、o=ow|9）。
		private val LETTER_NAME_OVERRIDE: Map<String, Pair<List<String>, List<Int>>> = mapOf(
			"a" to (listOf("ey") to listOf(9)),
		)

		private val PUNCTUATION = setOf("!", "?", "…", ",", ".", "'", "-")

		// 全形/中文標點 → 模型認的半形標點 token（複刻訓練端 chinese_zhuyin 的 rep_map）。
		// 模型只認 PUNCTUATION 那幾個，故全形標點要先正規化，否則不發停頓。
		private val PUNCT_NORMALIZE = mapOf(
			"，" to ",", "。" to ".", "！" to "!", "？" to "?", "：" to ",", "；" to ",",
			"、" to ",", "·" to ",", "「" to "'", "」" to "'", "『" to "'", "』" to "'",
			"（" to "'", "）" to "'", "《" to "'", "》" to "'", "【" to "'", "】" to "'",
			"—" to "-", "～" to "-", "～" to "-", "…" to "…", "⋯" to "…",
			"“" to "'", "”" to "'", "‘" to "'", "’" to "'",
		)

		private val TONE_MARKS = mapOf('ˊ' to 2, 'ˇ' to 3, 'ˋ' to 4, '˙' to 5)

		private val INITIALS = mapOf(
			'ㄅ' to "b", 'ㄆ' to "p", 'ㄇ' to "m", 'ㄈ' to "f", 'ㄉ' to "d", 'ㄊ' to "t",
			'ㄋ' to "n", 'ㄌ' to "l", 'ㄍ' to "g", 'ㄎ' to "k", 'ㄏ' to "h", 'ㄐ' to "j",
			'ㄑ' to "q", 'ㄒ' to "x", 'ㄓ' to "zh", 'ㄔ' to "ch", 'ㄕ' to "sh", 'ㄖ' to "r",
			'ㄗ' to "z", 'ㄘ' to "c", 'ㄙ' to "s",
		)

		private val FINALS = mapOf(
			"ㄚ" to "a", "ㄛ" to "o", "ㄜ" to "e", "ㄝ" to "e", "ㄞ" to "ai", "ㄟ" to "ei",
			"ㄠ" to "ao", "ㄡ" to "ou", "ㄢ" to "an", "ㄣ" to "en", "ㄤ" to "ang",
			"ㄥ" to "eng", "ㄦ" to "er", "ㄧ" to "i", "ㄨ" to "u", "ㄩ" to "v",
			"ㄧㄚ" to "ia", "ㄧㄛ" to "io", "ㄧㄝ" to "ie", "ㄧㄞ" to "iai", "ㄧㄠ" to "iao",
			"ㄧㄡ" to "iu", "ㄧㄢ" to "ian", "ㄧㄣ" to "in", "ㄧㄤ" to "iang", "ㄧㄥ" to "ing",
			"ㄨㄚ" to "ua", "ㄨㄛ" to "uo", "ㄨㄞ" to "uai", "ㄨㄟ" to "ui", "ㄨㄢ" to "uan",
			"ㄨㄣ" to "un", "ㄨㄤ" to "uang", "ㄨㄥ" to "ong",
			"ㄩㄝ" to "ve", "ㄩㄢ" to "van", "ㄩㄣ" to "vn", "ㄩㄥ" to "iong",
		)

		private val ZERO_FINAL_SYLLABLE = mapOf(
			"zh" to "zhi", "ch" to "chi", "sh" to "shi", "r" to "ri",
			"z" to "zi", "c" to "ci", "s" to "si",
		)

		// 零聲母完整拼寫（複刻 chinese_zhuyin.py 的 _ZERO_INITIAL）
		private val ZERO_INITIAL = mapOf(
			"i" to "yi", "ia" to "ya", "io" to "yo", "ie" to "ye", "iai" to "yai",
			"iao" to "yao", "iu" to "you", "ian" to "yan", "in" to "yin",
			"iang" to "yang", "ing" to "ying", "iong" to "yong",
			"u" to "wu", "ua" to "wa", "uo" to "wo", "uai" to "wai", "ui" to "wei",
			"uan" to "wan", "un" to "wen", "uang" to "wang", "ong" to "weng",
			"v" to "yu", "ve" to "yue", "van" to "yuan", "vn" to "yun",
			"e" to "e", "er" to "er", "a" to "a", "o" to "o", "ai" to "ai",
			"ei" to "ei", "ao" to "ao", "ou" to "ou", "an" to "an", "en" to "en",
			"ang" to "ang", "eng" to "eng",
		)

		// opencpop 未收、但會輸出的罕見音節（同 chinese_zhuyin.py 的 _EXTRA_PINYIN_SYMBOL）
		private val EXTRA_PINYIN_SYMBOL = mapOf(
			"lvan" to listOf("l", "van"),
			"yai" to listOf("y", "ai"),
		)
	}
}
