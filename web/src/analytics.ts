/**
 * 匿名使用數據（GA4，gtag.js）。對應 Android 版的 analytics/Analytics.kt，事件名稱與參數盡量相同，
 * 送進同一個 GA 資源（「幼兒益智遊戲」，property 539224536）的網頁串流（與 kid-puzzle 網頁版共用）。
 *
 * 品牌政策（見 CLAUDE.md「匿名使用數據」）：匿名、**絕不上傳選項文字或語音內容**。
 * - 不收集廣告相關資料：關閉 Google 信號、廣告個人化，廣告類的同意預設拒絕。
 * - cookie 加前綴、限定在 base 底下：同一個 origin（totside.github.io）有其他專案，
 *   用預設的 `_ga`（Path=/）會跟其他專案共用 client id。
 * - 離線佇列暫時不做（2026-12-03 使用者決定），離線時的事件會遺失。
 * - 開發時（dev server）不送，只在 console 印出。
 * - gtag.js 有 CORS 與 `CORP: cross-origin` 標頭，在 COEP require-corp 下載得進來
 *   （2026-12-03 確認）。
 */

/**
 * GA4 網頁串流的評估 ID。與 kid-puzzle 網頁版共用同一條串流（2026-12-03 使用者決定：
 * GA 建議一個網站一條網頁串流）；兩個 App 用網頁路徑（/kid-choice/、/kid-puzzle/）或
 * 畫面類別（KidChoice、KidPuzzle）區分。
 */
const MEASUREMENT_ID = "G-VWMRLEQHPG";

const COOKIE_PREFIX = "kid_choice";
/** 畫面類別：與 Android 版相同，用來在 GA 報表裡跟 kid-puzzle（KidPuzzle）區分 */
const SCREEN_CLASS = "KidChoice";

type Params = Record<string, string | number | boolean | undefined>;

declare global {
	interface Window {
		dataLayer?: unknown[];
	}
}

let enabled = false;

/** gtag 的呼叫方式：把 arguments 物件推進 dataLayer（gtag.js 規定要用 arguments，不能用陣列） */
function gtag(..._args: unknown[]): void {
	// eslint-disable-next-line prefer-rest-params -- gtag.js 只認得 arguments 物件
	window.dataLayer?.push(arguments);
}

export function initAnalytics(): void {
	if(!MEASUREMENT_ID || !import.meta.env.PROD) return;
	try {
		window.dataLayer = window.dataLayer ?? [];
		gtag("consent", "default", {
			ad_storage: "denied",
			ad_user_data: "denied",
			ad_personalization: "denied",
			analytics_storage: "granted",
		});
		gtag("js", new Date());
		gtag("config", MEASUREMENT_ID, {
			cookie_prefix: COOKIE_PREFIX,
			cookie_path: import.meta.env.BASE_URL,
			cookie_flags: "SameSite=Lax;Secure",
			allow_google_signals: false,
			allow_ad_personalization_signals: false,
		});
		const script = document.createElement("script");
		script.async = true;
		// COEP require-corp：跨來源的腳本要用 CORS 載入
		script.crossOrigin = "anonymous";
		script.src = `https://www.googletagmanager.com/gtag/js?id=${MEASUREMENT_ID}`;
		document.head.appendChild(script);
		enabled = true;
	} catch {
		enabled = false;
	}
}

function log(name: string, params: Params = {}): void {
	// 布林轉成 "true"／"false" 字串（與 Android 版相同，GA 報表才能當維度用）
	const p: Record<string, string | number> = {};
	for(const [k, v] of Object.entries(params)) {
		if(v === undefined) continue;
		p[k] = typeof v === "boolean" ? String(v) : v;
	}
	if(!import.meta.env.PROD) {
		console.debug(`[analytics] ${name}`, p);
		return;
	}
	if(!enabled) return;
	try {
		gtag("event", name, p);
	} catch {
		// 數據送不出去不影響使用
	}
}

// ===== 畫面 =====

/** 切換畫面：`setup`（準備選項）／`choice`（選擇畫面） */
export function logScreenView(screenName: "setup" | "choice"): void {
	log("screen_view", { screen_name: screenName, screen_class: SCREEN_CLASS });
}

// ===== 選擇流程 =====

export type OptionSource = "manual" | "favorites" | "history";

export function logChoiceStart(p: {
	optionCount: number;
	source: OptionSource;
	shuffle: boolean;
	bulkVoice: boolean;
	roundIndex: number;
}): void {
	log("choice_start", {
		option_count: p.optionCount,
		option_source: p.source,
		shuffle_enabled: p.shuffle,
		bulk_voice: p.bulkVoice,
		round_index: p.roundIndex,
	});
}

/** 選擇畫面裡點選一個選項；position 從左數第幾個（1 起算） */
export function logOptionTap(position: number, optionCount: number): void {
	log("option_tap", { option_position: position, option_count: optionCount });
}

export function logChoiceEnd(p: {
	durationSec: number;
	tapCount: number;
	optionCount: number;
	roundIndex: number;
}): void {
	log("choice_end", {
		duration_sec: p.durationSec,
		tap_count: p.tapCount,
		option_count: p.optionCount,
		round_index: p.roundIndex,
	});
}

// ===== 語音引擎 =====

/**
 * 語音引擎可用。網頁版特有的參數：
 * - engine_mode：`model`（自家模型）／`system`（舊瀏覽器改用系統語音）
 * - model_downloaded：這次有下載模型（沒有用快取）；對應 Android 的 model_copied
 * - threads：WASM 實際的執行緒數；isolated：是否進入 cross-origin isolation
 */
export function logEngineReady(p: {
	initMs: number;
	mode: "model" | "system";
	modelDownloaded?: boolean;
	/** 模型有沒有存進 Cache Storage（false = 存不進去，下次要重新下載） */
	modelCached?: boolean;
	threads?: number;
	isolated: boolean;
}): void {
	log("tts_engine_ready", {
		init_ms: Math.round(p.initMs),
		engine_mode: p.mode,
		model_downloaded: p.modelDownloaded,
		model_cached: p.modelCached,
		threads: p.threads,
		isolated: p.isolated,
	});
}

/**
 * 語音引擎啟動失敗：只送階段代碼與原因分類，**不送錯誤訊息**（可能含網址等資訊）。
 * error_type 與 Android 版同名（那邊是例外類別名稱）；網頁版下載模型失敗時是
 * network／incomplete／http_<狀態碼>／out_of_memory，其餘階段是例外類別名稱。
 */
export function logEngineError(stage: string, type?: string): void {
	log("tts_engine_error", { error_stage: stage, error_type: type });
}

function round3(x: number): number {
	return Math.round(x * 1000) / 1000;
}

/** 每次實際合成（快取命中不送）；cold = 這次開啟後第一次合成 */
export function logSynthesis(p: {
	synthMs: number;
	audioMs: number;
	charCount: number;
	cold: boolean;
}): void {
	log("tts_synthesis", {
		synth_ms: Math.round(p.synthMs),
		audio_ms: Math.round(p.audioMs),
		char_count: p.charCount,
		cold: p.cold,
		rtf: p.audioMs > 0 ? round3(p.synthMs / p.audioMs) : undefined,
	});
}
