/**
 * 把逐字注音轉成 MeloTTS 模型吃的「音素 id + 聲調 id」序列。
 *
 * 複製自 melo-test 的 web/src/tts/phonemizer.ts（2026-12-03），兩邊改規則時要一起改；之後會抽成共用套件。
 * 移植自 App 的 ZhuyinPhonemizer.kt（再上游是訓練端的 chinese_zhuyin.py），規則必須三邊一致：
 * 注音 →（注音→拼音+聲調數字，零聲母／罕見音節規則）→ 查 opencpop（拼音→音素）→ 查 tokens.txt（音素→id）。
 *
 * - 標點當成音素 token（聲調 0），與 MeloTTS 訓練一致。
 * - 首尾固定加 "_"（id／聲調 0），與 chinese_mix.g2p 一致。
 * - 英文詞典（lexicon_en.txt，5 MB）只在遇到英文字母時才載入（{@link needsEnglish}）。
 */
export interface TokenIds {
	tokens: number[];
	tones: number[];
}

export class Phonemizer {
	private readonly tokenToId = new Map<string, number>();
	private readonly pinyinToSymbol = new Map<string, string[]>();
	private enLexicon: Map<string, [string[], number[]]> | null = null;

	constructor(tokensText: string, opencpopText: string) {
		for(const line of tokensText.split(/\r?\n/)) {
			const p = line.split(" ");
			if(p.length >= 2) this.tokenToId.set(p[0], Number(p[1]));
		}
		for(const line of opencpopText.split(/\r?\n/)) {
			const p = line.split("\t");
			if(p.length >= 2) this.pinyinToSymbol.set(p[0], p[1].trim().split(" "));
		}
		for(const [k, v] of Object.entries(EXTRA_PINYIN_SYMBOL)) {
			this.pinyinToSymbol.set(k, v);
		}
	}

	get hasEnglish(): boolean {
		return this.enLexicon !== null;
	}

	/** 載入英文詞典。格式：詞 音素... | 聲調... */
	loadEnglish(lexiconText: string): void {
		const map = new Map<string, [string[], number[]]>();
		for(const line of lexiconText.split(/\r?\n/)) {
			const bar = line.indexOf(" | ");
			if(bar < 0) continue;
			const left = line.substring(0, bar).split(" ");
			const right = line.substring(bar + 3).trim().split(" ");
			if(left.length < 2) continue;
			const phones = left.slice(1);
			const tones = right.map(Number).filter(n => !isNaN(n));
			if(phones.length !== tones.length) continue;
			map.set(left[0], [phones, tones]);
		}
		this.enLexicon = map;
	}

	/**
	 * @param chars    逐字（以 code point 切分）
	 * @param readings zhuyin 的逐字注音（含變調；非漢字為空字串），與 chars 等長
	 * @returns 音素 id + 聲調 id（已含首尾 _，尚未穿插 blank），轉不出的字略過
	 */
	toTokenIds(chars: string[], readings: string[]): TokenIds {
		const phones: string[] = ["_"];
		const tones: number[] = [0];

		let i = 0;
		while(i < chars.length) {
			const ch = chars[i];
			const zhuyin = readings[i] ?? "";

			// 英文字母：把連續的英文字母組回單字，查英文詞表
			if(isAsciiLetter(ch)) {
				let j = i;
				let word = "";
				while(j < chars.length && isAsciiLetter(chars[j])) {
					word += chars[j++];
				}
				this.appendEnglishWord(word.toLowerCase(), phones, tones);
				i = j;
				continue;
			}

			// 標點：先正規化（全形→半形），再當音素 token（聲調 0）
			const known = PUNCTUATION.has(ch) ? ch : null;
			const punct = PUNCT_NORMALIZE[ch] ?? known;
			if(punct !== null) {
				phones.push(punct);
				tones.push(0);
			} else if(zhuyin) {
				const pt = zhuyinToPinyinTone(zhuyin);
				const symbols = pt && this.pinyinToSymbol.get(pt[0]);
				if(pt && symbols) {
					for(const s of symbols) {
						phones.push(s);
						tones.push(pt[1]);
					}
				}
			}
			i++;
		}

		phones.push("_");
		tones.push(0);

		const unk = this.tokenToId.get("UNK") ?? 0;
		return { tokens: phones.map(p => this.tokenToId.get(p) ?? unk), tones };
	}

	/**
	 * 英文單字 → 音素+聲調。先查整詞；查不到（專有名詞）則逐字母拼讀（唸字母名）。
	 * 詞典還沒載入時整個略過（呼叫端應先依 {@link needsEnglish} 載入）。
	 */
	private appendEnglishWord(
		word: string, phones: string[], tones: number[]
	): void {
		const lex = this.enLexicon;
		if(!lex) return;
		const entry = lex.get(word);
		if(entry) {
			phones.push(...entry[0]);
			tones.push(...entry[1]);
			return;
		}
		for(const c of word) {
			const letter = LETTER_NAME_OVERRIDE[c] ?? lex.get(c);
			if(!letter) continue;
			phones.push(...letter[0]);
			tones.push(...letter[1]);
		}
	}
}

/** 文字裡有英文字母時才需要英文詞典 */
export function needsEnglish(text: string): boolean {
	return /[a-zA-Z]/.test(text);
}

function isAsciiLetter(ch: string): boolean {
	return ch.length === 1 && /[a-zA-Z]/.test(ch);
}

/** 單一注音（含聲調符號）→ [拼音音節, 聲調數字 1-5]。轉不出回 null。 */
function zhuyinToPinyinTone(zhuyin: string): [string, number] | null {
	if(!zhuyin) return null;
	const last = zhuyin[zhuyin.length - 1];
	let tone = 1;
	let bare = zhuyin;
	if(last in TONE_MARKS) {
		tone = TONE_MARKS[last];
		bare = zhuyin.slice(0, -1);
	}
	if(!bare) return null;

	// 整體認讀：單一聲母（ㄓㄔㄕㄖㄗㄘㄙ）
	if(bare.length === 1 && bare in INITIALS) {
		const init = INITIALS[bare];
		return [ZERO_FINAL_SYLLABLE[init] ?? init, tone];
	}

	let init = "";
	let rest = bare;
	if(bare[0] in INITIALS) {
		init = INITIALS[bare[0]];
		rest = bare.substring(1);
	}
	const fin = FINALS[rest];
	if(fin === undefined) return null;
	return [init ? init + fin : ZERO_INITIAL[fin] ?? fin, tone];
}

// 逐字母拼讀時的字母名覆寫：lexicon 的 "a" 收的是冠詞音 ah，字母名要唸 ey（「欸」）
const LETTER_NAME_OVERRIDE: Record<string, [string[], number[]]> = {
	a: [["ey"], [9]],
};

const PUNCTUATION = new Set(["!", "?", "…", ",", ".", "'", "-"]);

// 全形／中文標點 → 模型認的半形標點 token（複刻訓練端 chinese_zhuyin 的 rep_map）
const PUNCT_NORMALIZE: Record<string, string> = {
	"，": ",", "。": ".", "！": "!", "？": "?", "：": ",", "；": ",",
	"、": ",", "·": ",", "「": "'", "」": "'", "『": "'", "』": "'",
	"（": "'", "）": "'", "《": "'", "》": "'", "【": "'", "】": "'",
	"—": "-", "～": "-", "…": "…", "⋯": "…",
	"“": "'", "”": "'", "‘": "'", "’": "'",
};

const TONE_MARKS: Record<string, number> = { "ˊ": 2, "ˇ": 3, "ˋ": 4, "˙": 5 };

const INITIALS: Record<string, string> = {
	ㄅ: "b", ㄆ: "p", ㄇ: "m", ㄈ: "f", ㄉ: "d", ㄊ: "t",
	ㄋ: "n", ㄌ: "l", ㄍ: "g", ㄎ: "k", ㄏ: "h", ㄐ: "j",
	ㄑ: "q", ㄒ: "x", ㄓ: "zh", ㄔ: "ch", ㄕ: "sh", ㄖ: "r",
	ㄗ: "z", ㄘ: "c", ㄙ: "s",
};

const FINALS: Record<string, string> = {
	ㄚ: "a", ㄛ: "o", ㄜ: "e", ㄝ: "e", ㄞ: "ai", ㄟ: "ei",
	ㄠ: "ao", ㄡ: "ou", ㄢ: "an", ㄣ: "en", ㄤ: "ang",
	ㄥ: "eng", ㄦ: "er", ㄧ: "i", ㄨ: "u", ㄩ: "v",
	ㄧㄚ: "ia", ㄧㄛ: "io", ㄧㄝ: "ie", ㄧㄞ: "iai", ㄧㄠ: "iao",
	ㄧㄡ: "iu", ㄧㄢ: "ian", ㄧㄣ: "in", ㄧㄤ: "iang", ㄧㄥ: "ing",
	ㄨㄚ: "ua", ㄨㄛ: "uo", ㄨㄞ: "uai", ㄨㄟ: "ui", ㄨㄢ: "uan",
	ㄨㄣ: "un", ㄨㄤ: "uang", ㄨㄥ: "ong",
	ㄩㄝ: "ve", ㄩㄢ: "van", ㄩㄣ: "vn", ㄩㄥ: "iong",
};

const ZERO_FINAL_SYLLABLE: Record<string, string> = {
	zh: "zhi", ch: "chi", sh: "shi", r: "ri",
	z: "zi", c: "ci", s: "si",
};

// 零聲母完整拼寫（複刻 chinese_zhuyin.py 的 _ZERO_INITIAL）
const ZERO_INITIAL: Record<string, string> = {
	i: "yi", ia: "ya", io: "yo", ie: "ye", iai: "yai",
	iao: "yao", iu: "you", ian: "yan", in: "yin",
	iang: "yang", ing: "ying", iong: "yong",
	u: "wu", ua: "wa", uo: "wo", uai: "wai", ui: "wei",
	uan: "wan", un: "wen", uang: "wang", ong: "weng",
	v: "yu", ve: "yue", van: "yuan", vn: "yun",
};

// opencpop 未收、但會輸出的罕見音節（同 chinese_zhuyin.py 的 _EXTRA_PINYIN_SYMBOL）
const EXTRA_PINYIN_SYMBOL: Record<string, string[]> = {
	lvan: ["l", "van"],
	yai: ["y", "ai"],
};
