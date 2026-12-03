/**
 * 系統語音合成（Web Speech API）：瀏覽器太舊、跑不動自家模型時的備援（見 platform.ts）。
 * 做法參考 melo-test 的 web/src/tts/systemSpeech.ts。
 *
 * - 2026-12-03 使用者決定：iOS 17 以下先不擋，改用系統語音，之後再決定要不要擋
 *   （手邊沒有實體機可以測）。系統語音的讀音與腔調跟字旁注音不一定一致。
 * - 第一次朗讀必須在使用者手勢裡直接呼叫 speak，否則 iOS 會靜音（點選選項就是手勢）。
 * - iOS 的 cancel() 有時清不掉已排進佇列的句子，所以一次只排一句。
 */

/** 自動選語音時偏好的語言，依序嘗試 */
const LANGS = ["zh-TW", "zh-Hant", "zh-HK", "zh-CN", "zh"];
/** 語速：與自家模型相同，比原速稍慢 */
const RATE = 0.85;

export const systemSpeechAvailable =
	typeof speechSynthesis !== "undefined" && typeof SpeechSynthesisUtterance !== "undefined";

const norm = (s: string): string => s.replace("_", "-").toLowerCase();

function pickVoice(): SpeechSynthesisVoice | null {
	const all = speechSynthesis.getVoices();
	for(const lang of LANGS) {
		const want = lang.toLowerCase();
		const hit = all.find(v => norm(v.lang) === want) ??
			all.find(v => norm(v.lang).startsWith(want));
		if(hit) return hit;
	}
	return null;
}

if(systemSpeechAvailable) {
	// 有些瀏覽器的語音清單是非同步載入的，先觸發一次
	speechSynthesis.getVoices();
}

/** 朗讀一段文字（會先停掉正在唸的）。要在使用者手勢裡直接呼叫 */
export function speakWithSystem(text: string): void {
	if(!systemSpeechAvailable) return;
	speechSynthesis.cancel();
	const u = new SpeechSynthesisUtterance(text);
	const voice = pickVoice();
	u.lang = voice?.lang ?? "zh-TW";
	if(voice) u.voice = voice;
	u.rate = RATE;
	speechSynthesis.speak(u);
}

export function stopSystemSpeech(): void {
	if(systemSpeechAvailable) speechSynthesis.cancel();
}
