package com.abstreamace.kidchoice.zhuyin

/**
 * 變調引擎：規則性變調（一、不、三聲連讀）。
 * 移植自 zhuyin-tw-data 專案的 src/sandhi.js（語言無關規則的參考實作）。
 * 注音字串的聲調符號一律置於末尾（一聲無符號）。
 */
object Sandhi {

	private const val SECOND = "ˊ"
	private const val FOURTH = "ˋ"
	private val TONE_MARKS = setOf('ˊ', 'ˇ', 'ˋ', '˙')

	// 數字符號集合：用於偵測「數字串」（逐字唸法，如電話號碼/門牌/樓名）情境，
	// 數字串中的「一」保持本調，不套用規則 A（見 RULES.md 規則 A「單念、序數、
	// 詞尾、數字串」例外）。例：一〇一（大樓）、二一〇、一一九（純數字唸法）。
	// 注意：不含「十百千萬億」等位值單位字——「一千」「一百」是有效數值組合詞
	// （1000、100），「一」須正常變調，不屬於逐字唸法（跟「一〇一」不同）。
	private val DIGIT_CHARS = setOf(
		"〇", "一", "二", "三", "四", "五", "六", "七", "八", "九", "零",
	)

	/** 取得注音字串的聲調符號（一聲回傳空字串） */
	private fun toneOf(zhuyin: String): String {
		if (zhuyin.isEmpty()) return ""
		val last = zhuyin.last()
		return if (last in TONE_MARKS) last.toString() else ""
	}

	/** 取得注音去掉聲調的音節本體 */
	private fun baseOf(zhuyin: String): String =
		if (toneOf(zhuyin).isNotEmpty()) zhuyin.dropLast(1) else zhuyin

	/** 以指定聲調符號重組注音 */
	private fun withTone(zhuyin: String, toneMark: String): String =
		baseOf(zhuyin) + toneMark

	private fun isSecond(z: String) = toneOf(z) == SECOND
	private fun isThird(z: String) = toneOf(z) == "ˇ"
	private fun isFourth(z: String) = toneOf(z) == FOURTH
	private fun isFirst(z: String) = toneOf(z) == ""

	/**
	 * 一個音節：原字 + 本調注音 + 詞邊界資訊。
	 * - wordId：所屬詞的編號；同詞同號、單獨字各自一號。null 表示未提供（fallback 反掃）。
	 * - fromWordStd：此音節是否來自 words.json 的 std（標示用，現行邏輯不影響變調）。
	 * - noSandhi：詞 entry 明文宣告 sandhi: false（如「喔喲」），該音節不參與三聲連讀。
	 */
	data class Syllable(
		val char: String,
		var zhuyin: String,
		val wordId: Int? = null,
		val fromWordStd: Boolean = false,
		val noSandhi: Boolean = false,
	)

	/**
	 * 對一串音節套用規則性變調。傳入的 zhuyin 為「本調」，回傳新串（不改動傳入資料）。
	 */
	fun apply(syllables: List<Syllable>): List<Syllable> {
		val s = syllables.map { it.copy() }
		applyYi(s)
		applyBu(s)
		applyThirdTone(s)
		return s
	}

	/** 規則 A：「一」後接四聲變二聲，後接其他聲調變四聲（序數/單念維持本調） */
	private fun applyYi(s: List<Syllable>) {
		for (i in s.indices) {
			if (s[i].char != "一") continue
			val next = s.getOrNull(i + 1) ?: continue
			// 序數語境：「第+一」結構（第一名、第一班、第一次、第一個…），「一」保留本調
			val prev = s.getOrNull(i - 1)
			if (prev != null && prev.char == "第") continue
			// 數字串語境：下一字為數字符號（電話號碼/門牌/樓名等逐字唸法，如「一〇一」
			// 「一一九」「三〇一」），「一」保留本調，不套用規則 A。
			// 「十一月」不受影響：「一」下一字是「月」，不在數字符號集合中。
			if (DIGIT_CHARS.contains(next.char)) continue
			if (isFourth(next.zhuyin)) {
				s[i].zhuyin = withTone(s[i].zhuyin, SECOND)
			} else if (isFirst(next.zhuyin) || isSecond(next.zhuyin) || isThird(next.zhuyin)) {
				s[i].zhuyin = withTone(s[i].zhuyin, FOURTH)
			}
		}
	}

	/** 規則 B：「不」後接四聲變二聲，否則維持四聲 */
	private fun applyBu(s: List<Syllable>) {
		for (i in s.indices) {
			if (s[i].char != "不") continue
			val next = s.getOrNull(i + 1) ?: continue
			if (isFourth(next.zhuyin)) {
				s[i].zhuyin = withTone(s[i].zhuyin, SECOND)
			}
		}
	}

	/**
	 * 規則 C：三聲連讀變調（詳細見 zhuyin-tw-data 專案 RULES.md「規則 C」）。
	 *
	 * 行為（兩階段）：
	 *   1. 同 wordId 內連續 ≥ 3 個三聲：前 N-1 變二、末字維持三。
	 *      例「展覽館」三三三 → 二二三；「總統府」同此。
	 *      光靠反掃無法處理（會得到 三二三）。
	 *   2. 全串右→左反掃（不分詞邊界）：每個三聲字若右鄰最終值為三聲，則變二聲。
	 *      例「你好」33→23、「我｜很好」3|33→反掃後 三二三（[很好] 內處理完後「我」
	 *      看「很」的最終值=二，故不變）、跨詞 3333→2323（跨詞處右鄰已變二、鏈自然中斷）。
	 *
	 * 注意：fromWordStd 仍參與兩階段——詞表 std 多數是本調（變調靠規則拼出），不該「定案」。
	 * 例：「就得」std=[ㄐㄧㄡˋ, ㄉㄟˇ] 是本調，「你就得走」中「得」右鄰「走」三聲時仍要變二。
	 *
	 * 若呼叫端未提供 wordId（全部 null）→ 跳過階段 1，只跑階段 2
	 *   （雙字三聲可正確處理；3 連續以上三聲無法處理）。
	 */
	private fun applyThirdTone(s: List<Syllable>) {
		val hasWordId = s.any { it.wordId != null }

		// 階段 1：同 wordId 內連續 ≥ 3 個三聲 → 前 N-1 變二、末字維持。
		// 必須先做（在反掃之前），否則反掃會把這種詞算成 三二三。
		if (hasWordId) {
			var i = 0
			while (i < s.size) {
				if (s[i].noSandhi || !isThird(s[i].zhuyin)) { i++; continue }
				var j = i
				while (
					j + 1 < s.size &&
					s[j + 1].wordId == s[i].wordId &&
					!s[j + 1].noSandhi &&
					isThird(s[j + 1].zhuyin)
				) j++
				if (j - i >= 2) {
					// 連續 ≥ 3 個三聲（i..j 含 ≥ 3 個元素）→ 前 N-1 全變二
					for (k in i until j) s[k].zhuyin = withTone(s[k].zhuyin, SECOND)
				}
				i = j + 1
			}
		}

		// 階段 2：全串右→左反掃,補處理「3+3」這種一般情形(跨詞也適用)。
		// noSandhi 旗標的音節(如「喔喲」)跳過。
		//
		// 詞內擴散原則:當 s[i] 因右鄰三聲而變二,且 s[i] 不是該詞的詞首
		// (s[i-1] 與 s[i] 同 wordId),則同詞前一字也視為「右鄰是三聲」繼續往前變,
		// 直到擴散到詞首為止。語意上:「同一詞範圍內會連續變,而非交錯變」。
		// 例「展覽舉辦」3333 → 辦不變、舉看辦不變、覽看舉變ˊ、展與覽同詞 → 展也變ˊ
		//    → 結果 2234(而非交錯的 3234)。
		var i = s.size - 2
		while (i >= 0) {
			if (s[i].noSandhi) { i--; continue }
			if (isThird(s[i].zhuyin) && isThird(s[i + 1].zhuyin)) {
				s[i].zhuyin = withTone(s[i].zhuyin, SECOND)
				// 詞內擴散:往左把同詞且為三聲的字一併變二。
				var k = i - 1
				while (
					k >= 0 &&
					!s[k].noSandhi &&
					s[k].wordId != null &&
					s[k].wordId == s[i].wordId &&
					isThird(s[k].zhuyin)
				) {
					s[k].zhuyin = withTone(s[k].zhuyin, SECOND)
					k--
				}
				i = k
			} else {
				i--
			}
		}
	}
}
