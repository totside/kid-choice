/**
 * 語音引擎（主執行緒端）：管理 TTS worker、語音快取與播放。
 * 對應 Android 版的 KidChoiceApplication（引擎狀態）＋TtsCache（快取）＋TtsEngine（播放）。
 *
 * - App 一啟動就呼叫 {@link startEngine}，背景下載模型並建立 session；狀態放在 {@link engine}，
 *   設定畫面的「開始選擇」按鈕依它決定能不能按。
 * - 快取以選項文字為鍵，跨輪次保留：進入選擇畫面時先 {@link prune} 掉這次用不到的，
 *   再 {@link prewarm} 背景合成這次的選項（已經有的不重做）；點選時 {@link speak} 等合成完成就播。
 * - worker 依序合成（Android 版是並發合成，網頁版只有一個 session，排隊即可）。
 * - 跑不動模型的舊瀏覽器（iOS 17 以下）改用系統語音（mode = "system"）：
 *   worker 照樣建立（字旁注音要用），但不載入模型。
 */
import { reactive } from "vue";

import { logEngineError, logEngineReady, logSynthesis } from "../analytics";
import { numberToChinese } from "./numberToChinese";
import { Player } from "./player";
import { speakWithSystem, stopSystemSpeech, systemSpeechAvailable } from "./systemSpeech";

import type { FromWorker, LoadInfo, ToWorker } from "./protocol";

export type EngineStatus = "loading" | "ready" | "error";
/** model：自家台灣腔模型；system：瀏覽器內建的系統語音（備援） */
export type EngineMode = "model" | "system";

export const engine = reactive({
	mode: "model" as EngineMode,
	status: "loading" as EngineStatus,
	/** 目前的載入階段（顯示在按鈕上） */
	stage: "",
	loaded: 0,
	total: 0,
	error: "",
	info: null as LoadInfo | null,
});

interface SynthResult {
	samples: Float32Array;
	sampleRate: number;
}

interface CacheEntry {
	id: number;
	/** 字數（給匿名使用數據） */
	charCount: number;
	promise: Promise<SynthResult | null>;
	resolve: (r: SynthResult | null) => void;
}

const player = new Player();
let worker: Worker | null = null;
let seq = 0;
/** 語音快取：選項文字 → 合成結果（可能還在合成中） */
const cache = new Map<string, CacheEntry>();
/** 合成請求 id → 快取項目 */
const bySynthId = new Map<number, CacheEntry>();
/** 引擎還沒就緒時先排著的合成請求（就緒後才送進 worker） */
let waitingSends: { id: number, text: string }[] = [];
interface AnnotateWaiter {
	resolve: (r: string[][]) => void;
	reject: (e: Error) => void;
}
const annotateWaiters = new Map<number, AnnotateWaiter>();
let speakToken = 0;
/** 開始啟動引擎的時間（算 init_ms） */
let startAt = 0;
/** 這次開啟後是否還沒合成過（tts_synthesis 的 cold） */
let firstSynthesis = true;

function send(msg: ToWorker): void {
	worker?.postMessage(msg);
}

/** WASM 執行緒數：有 cross-origin isolation 才能多執行緒（最多 4 緒；A8 實測 8 緒會記憶體不足） */
function threadCount(): number {
	if(!globalThis.crossOriginIsolated) return 1;
	return Math.max(1, Math.min(4, navigator.hardwareConcurrency || 4));
}

export function startEngine(mode: EngineMode): void {
	if(worker) return;
	engine.mode = mode;
	startAt = performance.now();
	try {
		// new URL 要直接寫在 new Worker 裡，Rspack 才認得出這是 worker 入口
		worker = new Worker(
			new URL("./tts.worker.ts", import.meta.url),
			{ type: "module" }
		);
	} catch {
		// 太舊的瀏覽器沒有 module worker：系統語音模式照樣能用（只是沒有注音）
		worker = null;
	}
	const handler = (e: MessageEvent<FromWorker>): void => onMessage(e.data);
	if(mode === "system") {
		if(worker) worker.onmessage = handler;
		if(systemSpeechAvailable) {
			engine.status = "ready";
			const isolated = globalThis.crossOriginIsolated;
			logEngineReady({ initMs: 0, mode, isolated });
		} else {
			fail("這個瀏覽器版本太舊，也沒有內建的語音合成，無法朗讀", "no_speech_synthesis");
		}
		return;
	}
	if(!worker) {
		fail("這個瀏覽器不支援 Web Worker，無法載入語音引擎", "no_worker");
		return;
	}
	worker.onmessage = handler;
	worker.onerror = e => fail(`語音引擎發生錯誤：${e.message}`, "worker_error");
	const baseUrl = new URL(import.meta.env.BASE_URL, location.href).href;
	send({ type: "init", config: { threads: threadCount() }, baseUrl });
}

/** @param stageCode 失敗的階段代碼（給匿名使用數據；不送 message） */
function fail(message: string, stageCode: string, errorType?: string): void {
	if(engine.status !== "error") logEngineError(stageCode, errorType);
	Object.assign(engine, { status: "error", error: message, stage: "" });
	for(const e of bySynthId.values()) e.resolve(null);
	bySynthId.clear();
	cache.clear();
	waitingSends = [];
}

function onReady(info: LoadInfo): void {
	Object.assign(engine, { status: "ready", stage: "", info });
	logEngineReady({
		initMs: performance.now() - startAt,
		mode: "model",
		modelDownloaded: !info.fromCache,
		modelCached: info.modelCached,
		threads: info.threads,
		isolated: globalThis.crossOriginIsolated,
	});
	for(const s of waitingSends) send({ type: "synth", ...s });
	waitingSends = [];
}

function onAudio(msg: Extract<FromWorker, { type: "audio" }>): void {
	const entry = bySynthId.get(msg.id);
	bySynthId.delete(msg.id);
	const { samples, sampleRate } = msg;
	if(entry) {
		logSynthesis({
			synthMs: msg.inferMs,
			audioMs: samples.length / sampleRate * 1000,
			charCount: entry.charCount,
			cold: firstSynthesis,
		});
		firstSynthesis = false;
	}
	entry?.resolve({ samples, sampleRate });
}

function onMessage(msg: FromWorker): void {
	switch(msg.type) {
		case "progress":
			engine.stage = msg.stage;
			engine.loaded = msg.loaded ?? 0;
			engine.total = msg.total ?? 0;
			break;
		case "ready":
			onReady(msg.info);
			break;
		case "audio":
			onAudio(msg);
			break;
		case "annotated": {
			const w = annotateWaiters.get(msg.id);
			annotateWaiters.delete(msg.id);
			w?.resolve(msg.readings);
			break;
		}
		case "error":
			if(msg.id === undefined) {
				fail(msg.message, msg.stage ?? "unknown", msg.errorType);
			} else if(annotateWaiters.has(msg.id)) {
				annotateWaiters.get(msg.id)!.reject(new Error(msg.message));
				annotateWaiters.delete(msg.id);
			} else {
				// 單段合成失敗：當成沒有語音（不朗讀），不影響其他選項
				bySynthId.get(msg.id)?.resolve(null);
				bySynthId.delete(msg.id);
			}
			break;
		default:
			break;
	}
}

/** 逐字注音（顯示用）。worker 一建立就能查，不必等模型載入完成 */
export function annotate(texts: string[]): Promise<string[][]> {
	return new Promise((resolve, reject) => {
		if(!worker) {
			reject(new Error("語音引擎尚未啟動"));
			return;
		}
		const id = ++seq;
		annotateWaiters.set(id, { resolve, reject });
		// 複製成一般陣列：傳進來的可能是 Vue 的 reactive proxy，postMessage 會丟 DataCloneError
		send({ type: "annotate", id, texts: [...texts] });
	});
}

function getOrCreate(text: string): CacheEntry {
	const hit = cache.get(text);
	if(hit) return hit;
	let resolve!: (r: SynthResult | null) => void;
	const promise = new Promise<SynthResult | null>(r => {
		resolve = r;
	});
	const charCount = [...text].length;
	const entry: CacheEntry = { id: ++seq, charCount, promise, resolve };
	if(engine.status === "error") {
		resolve(null);
		return entry;
	}
	cache.set(text, entry);
	bySynthId.set(entry.id, entry);
	// 只在朗讀時把阿拉伯數字轉成中文（畫面上仍顯示阿拉伯數字）
	const req = { id: entry.id, text: numberToChinese(text) };
	if(engine.status === "ready") send({ type: "synth", ...req });
	else waitingSends.push(req);
	return entry;
}

/** 背景合成這批選項（已經有的不重做） */
export function prewarm(texts: string[]): void {
	if(engine.mode === "system") return;
	for(const t of texts) getOrCreate(t);
}

/** 清掉不在 keep 裡的快取；還沒開始合成的直接取消，重疊的沿用 */
export function prune(keep: string[]): void {
	const keepSet = new Set(keep);
	const dropped: number[] = [];
	for(const [text, entry] of cache) {
		if(keepSet.has(text)) continue;
		cache.delete(text);
		if(bySynthId.has(entry.id)) {
			bySynthId.delete(entry.id);
			dropped.push(entry.id);
			entry.resolve(null);
		}
	}
	if(!dropped.length) return;
	const drop = new Set(dropped);
	waitingSends = waitingSends.filter(s => !drop.has(s.id));
	send({ type: "cancel", ids: dropped });
}

/**
 * 在使用者手勢裡解鎖音訊（設定畫面按「開始選擇」時）。
 * 要同步呼叫，不能放在 await 之後。
 */
export function unlockAudio(): void {
	if(engine.mode === "model") player.unlock();
}

/**
 * 朗讀一個選項：快取有就等它合成完成後播放（還在合成中也一樣等），沒有就現場合成。
 * 要在點選的手勢處理函式裡直接呼叫（順便恢復 AudioContext）。
 * 等待期間又點了別的選項時，舊的不播。
 */
export async function speak(text: string): Promise<void> {
	if(engine.mode === "system") {
		// 系統語音要在手勢裡同步呼叫（iOS），所以不能有任何 await
		speakWithSystem(text);
		return;
	}
	player.unlock();
	player.stop();
	const token = ++speakToken;
	const result = await getOrCreate(text).promise;
	if(token !== speakToken || !result) return;
	player.play(result.samples, result.sampleRate);
}

export function stopSpeaking(): void {
	speakToken++;
	player.stop();
	if(engine.mode === "system") stopSystemSpeech();
}
