/// <reference lib="webworker" />
/**
 * TTS worker：注音（zhuyin 斷詞＋變調）、音素 id 與 ONNX 推論都在這裡，主執行緒不會卡住。
 * 從 melo-test 的 web/src/tts/tts.worker.ts 精簡而來（2026-12-03），下載、快取與推論的做法相同。
 *
 * 對應 Android 版的 TtsEngine.synthesize＋fork 的 GenerateFromTokens：
 * 音素 id／聲調 id 各自穿插 blank（id 0），再組成 MeloTTS 匯出的 7 個輸入。
 */
import { resolve } from "@taiwan-tts/zhuyin";

import { errType, fetchModel } from "./model";
import { needsEnglish, Phonemizer } from "./phonemizer";

import type * as Ort from "onnxruntime-web";
import type { EngineConfig, FromWorker, ToWorker } from "./protocol";

declare const self: DedicatedWorkerGlobalScope;

/** 模型檔名（App 的 assets/taiwan-tts/ 裡的同一份：Vocos＋逐段回音消除，adaptive 版） */
const MODEL_FILE = "model.onnx";
const SAMPLE_RATE = 44100; // 模型 metadata 的 sample_rate

/**
 * 合成參數，與 Android 版相同：給小朋友聽的語速比原速稍慢（0.85 倍）；
 * noise_scale／noise_scale_w 是 sherpa 的 VITS 預設值。
 */
const SPEED = 0.85;
const NOISE_SCALE = 0.667;
const NOISE_SCALE_W = 0.8;

/** 注音：台灣俗讀優先、套用變調（與 Android 版的 annotate(preferFolk = true) 相同） */
const RESOLVE_OPTIONS = { folk: true, sandhi: true };

let ort: typeof Ort;
let session: Ort.InferenceSession | null = null;
let phonemizer: Phonemizer | null = null;
let baseUrl = "";

/** 等待合成的請求；依序處理 */
let queue: { id: number, text: string }[] = [];
let running = false;
/** init 目前進行到哪一步（失敗時回報用）：畫面顯示的名稱與給匿名使用數據的代碼 */
let stage = "尚未開始";
let stageCode = "start";

function enter(name: string, code: string, show = true): void {
	stage = name;
	stageCode = code;
	if(show) post({ type: "progress", stage: name });
}

/** 把模型下載的進度轉給主執行緒 */
function progress(name: string, loaded?: number, total?: number): void {
	post({ type: "progress", stage: name, loaded, total });
}

function post(msg: FromWorker, transfer: Transferable[] = []): void {
	self.postMessage(msg, transfer);
}

self.onmessage = (e: MessageEvent<ToWorker>) => {
	const msg = e.data;
	switch(msg.type) {
		case "init":
			baseUrl = msg.baseUrl;
			init(msg.config).catch((err: unknown) => {
				const message = `語音引擎載入失敗（${stage}）：${errDetail(err)}`;
				post({ type: "error", message, stage: stageCode, errorType: errType(err) });
			});
			break;
		case "synth":
			queue.push(msg);
			pump().catch((err: unknown) => {
				post({ type: "error", message: errText(err) });
			});
			break;
		case "cancel": {
			const drop = new Set(msg.ids);
			queue = queue.filter(q => !drop.has(q.id));
			break;
		}
		case "annotate":
			try {
				const { texts } = msg;
				const readings = texts.map(t => resolve(t, RESOLVE_OPTIONS));
				post({ type: "annotated", id: msg.id, readings });
			} catch(err) {
				post({ type: "error", id: msg.id, message: errText(err) });
			}
			break;
		default:
			break;
	}
};

async function init(config: EngineConfig): Promise<void> {
	// 1) g2p 資料
	enter("載入注音資料", "g2p_load");
	const [tokens, opencpop] = await Promise.all([fetchText("tokens.txt"), fetchText("opencpop-strict.txt")]);
	phonemizer = new Phonemizer(tokens, opencpop);

	// 2) 模型檔（Cache Storage）
	let t = performance.now();
	enter("取得模型檔", "model_fetch", false);
	const modelUrl = new URL(baseUrl + MODEL_FILE, self.location.href).href;
	let model = await fetchModel(modelUrl, progress);
	const fetchMs = performance.now() - t;

	// 3) ORT（固定 1.23.2 的 WASM 版，見 rsbuild.config.ts）
	const dir = `${baseUrl}${ORT_DIR}`;
	enter("載入推論引擎", "ort_load");
	ort = await import(/* webpackIgnore: true */ `${dir}ort.wasm.min.mjs`) as typeof Ort;
	ort.env.wasm.wasmPaths = dir;
	ort.env.wasm.numThreads = config.threads;
	ort.env.wasm.proxy = false;

	enter("建立推論 session", "session_create");
	t = performance.now();
	try {
		session = await createSession(model.bytes);
	} catch(err) {
		// 快取裡的模型壞了（例如以前下載中斷、存進了不完整的檔案）：重新下載一次。
		// 2026-12-03 Android Chrome 實際發生過：「protobuf parsing failed」，
		// 之後每次開啟都讀到同一份壞檔。
		// 不先刪掉快取：下載成功才取代（cache.put 同一個網址），下載失敗（例如離線、或失敗的其實是別的原因）
		// 就保留原本的快取，回報原本的錯誤。
		if(!model.fromCache) throw err;
		enter("重新下載語音模型", "model_redownload");
		try {
			model = await fetchModel(modelUrl, progress, true);
		} catch {
			throw err;
		}
		enter("建立推論 session", "session_create");
		session = await createSession(model.bytes);
	}
	const sessionMs = performance.now() - t;

	post({
		type: "ready",
		info: {
			modelBytes: model.bytes.byteLength,
			fromCache: model.fromCache,
			modelCached: model.cached,
			fetchMs,
			sessionMs,
			threads: ort.env.wasm.numThreads ?? config.threads,
			wasmMaxMb: wasmMaxMb(),
		},
	});
}

function createSession(bytes: ArrayBuffer): Promise<Ort.InferenceSession> {
	return ort.InferenceSession.create(bytes, {
		executionProviders: ["wasm"],
		// WASM 關閉圖最佳化，記憶體峰值少一半以上，速度幾乎不變（melo-test 2026-12-03 實測）。
		// 開著時 ORT 會把壓縮儲存的權重全部展開成 fp32 常數，建 session 時兩份同時存在。
		graphOptimizationLevel: "disabled",
	});
}

async function pump(): Promise<void> {
	if(running) return;
	running = true;
	try {
		while(queue.length) {
			const req = queue.shift()!;
			try {
				await synth(req.id, req.text);
			} catch(err) {
				post({ type: "error", id: req.id, message: errText(err) });
			}
		}
	} finally {
		running = false;
	}
}

async function synth(id: number, text: string): Promise<void> {
	if(!session || !phonemizer) throw new Error("語音模型尚未載入");

	if(needsEnglish(text) && !phonemizer.hasEnglish) {
		phonemizer.loadEnglish(await fetchText("lexicon_en.txt"));
	}

	// 1) 文字 → 逐字注音（含變調）→ 音素 id＋聲調 id
	const chars = [...text];
	const readings = resolve(text, RESOLVE_OPTIONS);
	const { tokens, tones } = phonemizer.toTokenIds(chars, readings);
	if(tokens.length <= 2) throw new Error(`「${text}」轉不出音素`);

	// 2) 穿插 blank（metadata add_blank = 1）
	//    與 sherpa 的 AddBlank 相同：0 t1 0 t2 … tn 0
	const x = addBlank(tokens);
	const xt = addBlank(tones);
	const len = x.length;
	const feeds: Record<string, Ort.Tensor> = {
		x: new ort.Tensor("int64", toI64(x), [1, len]),
		x_lengths: new ort.Tensor("int64", toI64([len]), [1]),
		tones: new ort.Tensor("int64", toI64(xt), [1, len]),
		sid: new ort.Tensor("int64", toI64([0]), [1]),
		noise_scale: new ort.Tensor("float32", new Float32Array([NOISE_SCALE]), [1]),
		length_scale: new ort.Tensor("float32", new Float32Array([1 / SPEED]), [1]),
		noise_scale_w: new ort.Tensor("float32", new Float32Array([NOISE_SCALE_W]), [1]),
	};

	// 3) 推論
	const t = performance.now();
	const out = await session.run(feeds);
	const inferMs = performance.now() - t;
	const y = out.y;
	const samples = new Float32Array(y.data as Float32Array);
	y.dispose();

	post({ type: "audio", id, samples, sampleRate: SAMPLE_RATE, inferMs }, [samples.buffer]);
}

/** 膠合程式實際建立的記憶體上限（MB），見 rsbuild.config.ts 的 patchMemoryLimit */
function wasmMaxMb(): number | undefined {
	const g = globalThis as { __kidChoiceWasmMaxPages?: number };
	const pages = g.__kidChoiceWasmMaxPages;
	return pages === undefined ? undefined : pages / 16;
}

function addBlank(a: number[]): number[] {
	const out = new Array<number>(a.length * 2 + 1).fill(0);
	for(let i = 0; i < a.length; i++) out[i * 2 + 1] = a[i];
	return out;
}

function toI64(a: number[]): BigInt64Array {
	return BigInt64Array.from(a, v => BigInt(v));
}

async function fetchText(file: string): Promise<string> {
	const res = await fetch(baseUrl + file);
	if(!res.ok) throw new Error(`${file}：HTTP ${res.status}`);
	return res.text();
}

function errText(err: unknown): string {
	return err instanceof Error ? err.message : String(err);
}

/** 錯誤類型＋訊息＋堆疊（Safari 的 stack 不含訊息，所以分開列） */
function errDetail(err: unknown): string {
	if(!(err instanceof Error)) return String(err);
	const stack = err.stack ? `\n${err.stack}` : "";
	return `${err.name}: ${err.message}${stack}`;
}
