/**
 * 把文字中的阿拉伯數字轉成中文數字（數量式，整數含位值）。
 * 移植自 Android 版的 zhuyin/NumberToChinese.kt，兩邊要一致。
 *
 * 朗讀路徑只認得中文字的注音，阿拉伯數字查不到注音會被直接略過（不發音），
 * 所以**只在朗讀時**先把數字換成中文字；畫面上仍顯示原本輸入的阿拉伯數字。
 *
 * 規則（台灣習慣）：
 * - 整數依位值展開：十、百、千、萬、億。
 * - 「二」的變體：百位以上用「兩」（兩百、兩千、兩萬、兩億），個位與十位用「二」（二、十二、二十、二十二）。
 * - 小數點後逐位唸（3.14 → 三點一四）。
 * - 負號 → 「負」。
 * - 千分位逗號視為數字分隔（1,234 → 一千兩百三十四），不當標點。
 * - 位數過長（整數 > 16 位）超出「億」節點覆蓋範圍，退回逐位唸避免出錯。
 */
const DIGITS = "零一二三四五六七八九";
const SMALL_UNITS = ["", "十", "百", "千"];
const BIG_UNITS = ["", "萬", "億"];

function isDigit(c: string | undefined): boolean {
	return c !== undefined && c >= "0" && c <= "9";
}

/** 把 text 內的阿拉伯數字（可含千分位逗號、小數點、前置負號）轉為中文字 */
export function numberToChinese(text: string): string {
	let out = "";
	let i = 0;
	while(i < text.length) {
		const c = text[i];
		if(!isDigit(c)) {
			out += c;
			i++;
			continue;
		}
		// 貪婪吃下一個完整數字：整數部（允許內嵌千分位逗號）+ 選填小數部
		const start = i;
		let j = i;
		while(j < text.length && (isDigit(text[j]) || text[j] === "," && isDigit(text[j + 1]))) j++;
		let decimal: string | null = null;
		if(text[j] === "." && isDigit(text[j + 1])) {
			const dStart = j + 1;
			let k = dStart;
			while(isDigit(text[k])) k++;
			decimal = text.substring(dStart, k);
			j = k;
		}
		// 前置負號：僅在數字前緊鄰時視為負號
		const hasMinus = start > 0 && text[start - 1] === "-" && out.endsWith("-");
		if(hasMinus) out = out.slice(0, -1) + "負";

		const intEnd = decimal === null ? j : j - decimal.length - 1;
		const intPart = text.substring(start, intEnd).replaceAll(",", "");
		out += convertInteger(intPart);
		if(decimal !== null) {
			out += "點";
			for(const d of decimal) out += DIGITS[Number(d)];
		}
		i = j;
	}
	return out;
}

/**
 * 整數字串 → 中文數量式；過長則退回逐位唸。
 * 以四位為一組，由高組往低組串接，組後掛「萬／億」大節點。
 * 補零：非零位與前一個已輸出的位之間隔著 0 就補一個「零」（多個連續 0 只補一個）。
 */
function convertInteger(raw: string): string {
	const s = raw.replace(/^0+/, "") || "0";
	if(s === "0") return "零";
	if(s.length > 16) return [...s].map(d => DIGITS[Number(d)]).join("");

	const digits = [...s].map(Number);
	const n = digits.length;
	let out = "";
	let pendingZero = false;

	for(let i = 0; i < n; i++) {
		const d = digits[i];
		const posFromRight = n - 1 - i;
		const place = posFromRight % 4; // 0=個 1=十 2=百 3=千
		const group = Math.floor(posFromRight / 4); // 0=個位組 1=萬組 2=億組

		if(d === 0) {
			if(out) pendingZero = true;
			// 大節點邊界（每組個位）：該組有任何非零位就要掛節點
			const groupEdge = place === 0 && group > 0;
			if(groupEdge && groupHasNonZeroAbove(digits, group, -1)) {
				out += BIG_UNITS[group];
				pendingZero = false;
			}
			continue;
		}

		if(pendingZero) {
			out += "零";
			pendingZero = false;
		}
		if(d === 1 && place === 1 && i === 0) {
			// 「一十」→「十」（僅當它是整個數字的最高位，如 15 → 十五）
			out += SMALL_UNITS[place];
		} else {
			// 「兩萬／兩億」：此位是萬／億組的個位，且該組除個位外全為 0
			const soloTwo = place === 0 && group > 0 &&
				!groupHasNonZeroAbove(digits, group, 0);
			out += digitChar(d, place, soloTwo) + SMALL_UNITS[place];
		}
		if(place === 0 && group > 0) out += BIG_UNITS[group];
	}
	return out;
}

/** 第 group 個四位組內、位序高於 place 的位是否有非零 */
function groupHasNonZeroAbove(
	digits: number[], group: number, place: number
): boolean {
	const n = digits.length;
	for(let p = place + 1; p <= 3; p++) {
		const idx = n - 1 - (group * 4 + p);
		if(idx >= 0 && idx < n && digits[idx] !== 0) return true;
	}
	return false;
}

/** 2 的唸法：百、千位與「兩萬／兩億」用「兩」，十、個位用「二」 */
function digitChar(d: number, place: number, soloTwo: boolean): string {
	if(d !== 2) return DIGITS[d];
	return place >= 2 || soloTwo ? "兩" : "二";
}
