package com.abstreamace.kidchoice.zhuyin

/**
 * 把文字中的阿拉伯數字轉成中文數字（數量式，整數含位值）。
 *
 * 朗讀路徑（annotate → phonemizer）只認得中文字的注音，
 * 阿拉伯數字查不到注音會被直接略過（不發音）。故**只在 TTS 路徑**
 * （TtsEngine.textToTokens）annotate 前先在此把數字換成中文字。
 * 顯示端（字旁注音）不經過此轉換，畫面仍呈現使用者輸入的原始阿拉伯數字。
 *
 * 規則（台灣習慣）：
 * - 整數依位值展開：十、百、千、萬、億。
 * - 「二」的變體：百位以上用「兩」（兩百、兩千、兩萬、兩億），
 *   個位與十位用「二」（二、十二、二十、二十二）。
 * - 小數點後逐位唸（3.14 → 三點一四）。
 * - 負號 → 「負」。
 * - 千分位逗號視為數字分隔（1,234 → 一千兩百三十四），不當標點。
 * - 位數過長（整數 > 16 位）超出「億」節點覆蓋範圍，退回逐位唸避免出錯。
 */
object NumberToChinese {

	private val DIGITS = charArrayOf('零', '一', '二', '三', '四', '五', '六', '七', '八', '九')

	/** 把 [text] 內的阿拉伯數字（可含千分位逗號、小數點、前置負號）轉為中文字。 */
	fun convert(text: String): String {
		if (text.isEmpty()) return text
		val sb = StringBuilder(text.length)
		var i = 0
		while (i < text.length) {
			val c = text[i]
			if (!c.isAsciiDigit()) {
				sb.append(c)
				i++
				continue
			}
			// 貪婪吃下一個完整數字：整數部（允許內嵌千分位逗號）+ 選填小數部
			val start = i
			var j = i
			while (j < text.length && (text[j].isAsciiDigit() ||
					(text[j] == ',' && j + 1 < text.length && text[j + 1].isAsciiDigit()))) {
				j++
			}
			var decimal: String? = null
			if (j < text.length && text[j] == '.' && j + 1 < text.length && text[j + 1].isAsciiDigit()) {
				val dStart = j + 1
				var k = dStart
				while (k < text.length && text[k].isAsciiDigit()) k++
				decimal = text.substring(dStart, k)
				j = k
			}
			// 前置負號：僅在數字前緊鄰時視為負號
			val hasMinus = start > 0 && text[start - 1] == '-' &&
				// 避免把已輸出的「負」重複（sb 末尾若是我們剛加的「-」才算）
				sb.isNotEmpty() && sb.last() == '-'
			if (hasMinus) sb.deleteCharAt(sb.length - 1)

			val intPart = text.substring(start, if (decimal != null) j - decimal.length - 1 else j)
				.replace(",", "")

			if (hasMinus) sb.append('負')
			sb.append(convertNumber(intPart, decimal))
			i = j
		}
		return sb.toString()
	}

	/** 整數字串（無逗號、無正負號）+ 選填小數字串 → 中文。 */
	private fun convertNumber(intPart: String, decimal: String?): String {
		val sb = StringBuilder()
		sb.append(convertInteger(intPart))
		if (decimal != null) {
			sb.append('點')
			for (d in decimal) sb.append(DIGITS[d - '0'])
		}
		return sb.toString()
	}

	/**
	 * 整數字串 → 中文數量式；過長則退回逐位唸。
	 *
	 * 以四位為一組，由高組往低組串接，組後掛「萬／億」大節點。
	 * 補零規則：右→左掃描時，非零位若「與前一個已輸出的位之間隔著 0」就補一個「零」
	 * （多個連續 0 只補一個）；用 pendingZero 旗標統一處理段內與跨段的零間隙。
	 */
	private fun convertInteger(sRaw: String): String {
		val s = sRaw.trimStart('0').ifEmpty { "0" }
		if (s == "0") return "零"
		// 超過億×萬（16 位）不再處理位值，逐位唸避免錯誤
		if (s.length > 16) return s.map { DIGITS[it - '0'] }.joinToString("")

		val digits = s.map { it - '0' }
		val n = digits.size
		val smallUnits = arrayOf("", "十", "百", "千")   // 組內位：個十百千
		val bigUnits = arrayOf("", "萬", "億")             // 每四位一個大節點
		val out = StringBuilder()
		var pendingZero = false                            // 目前累積了未輸出的 0（且左側已有數字）

		for (i in 0 until n) {
			val d = digits[i]
			val posFromRight = n - 1 - i
			val placeInGroup = posFromRight % 4              // 0=個 1=十 2=百 3=千
			val groupIdx = posFromRight / 4                  // 0=個位組 1=萬組 2=億組

			if (d == 0) {
				if (out.isNotEmpty()) pendingZero = true
				// 大節點邊界（每組個位）：若該組有任何非零位，仍要掛節點
				if (placeInGroup == 0 && groupIdx > 0 && groupHasNonZero(digits, n, groupIdx)) {
					out.append(bigUnits[groupIdx])
					pendingZero = false
				}
				continue
			}

			if (pendingZero) {
				out.append('零')
				pendingZero = false
			}
			// 「一十」→「十」（僅當它是整個數字的最高位，如 15→十五）
			if (d == 1 && placeInGroup == 1 && i == 0) {
				out.append(smallUnits[placeInGroup])
			} else {
				// 「兩萬／兩億」：僅當此位是萬／億組個位、且該組除個位外全為 0（整組＝2）
				val soloTwoInBigGroup = placeInGroup == 0 && groupIdx > 0 &&
					!groupHasNonZeroAbovePlace(digits, n, groupIdx, 0)
				out.append(digitChar(d, placeInGroup, soloTwoInBigGroup))
				out.append(smallUnits[placeInGroup])
			}
			// 組個位：掛「萬／億」節點
			if (placeInGroup == 0 && groupIdx > 0) out.append(bigUnits[groupIdx])
		}
		return out.toString()
	}

	/** 第 [groupIdx] 個四位組（0=個位組）內是否有非零位。 */
	private fun groupHasNonZero(digits: List<Int>, n: Int, groupIdx: Int): Boolean =
		groupHasNonZeroAbovePlace(digits, n, groupIdx, -1)

	/** 第 [groupIdx] 組內、位序（0=個…3=千）高於 [place] 的位是否有非零。 */
	private fun groupHasNonZeroAbovePlace(digits: List<Int>, n: Int, groupIdx: Int, place: Int): Boolean {
		val base = groupIdx * 4
		for (p in (place + 1)..3) {
			val idx = n - 1 - (base + p)
			if (idx in digits.indices && digits[idx] != 0) return true
		}
		return false
	}

	/**
	 * 取數字字元。2 的唸法：百、千位一律「兩」（兩百、兩千）；十、個位一律「二」（二十、十二、二）；
	 * 唯獨 [soloTwoInBigGroup]（整組恰＝2 且後接萬／億）時唸「兩」（兩萬、兩億）。
	 */
	private fun digitChar(d: Int, placeInGroup: Int, soloTwoInBigGroup: Boolean): Char {
		if (d != 2) return DIGITS[d]
		if (placeInGroup >= 2) return '兩'          // 百、千
		if (soloTwoInBigGroup) return '兩'          // 兩萬、兩億
		return '二'                                 // 十、個
	}

	private fun Char.isAsciiDigit() = this in '0'..'9'
}
