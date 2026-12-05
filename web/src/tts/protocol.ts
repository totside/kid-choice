/**
 * 主執行緒與 TTS worker 之間的訊息格式。
 * 從 melo-test 的 web/src/tts/protocol.ts 精簡而來：
 * 只有一種設定（adaptive 模型、ORT 1.23.2、WASM），
 * 另外加上給畫面顯示用的注音查詢（annotate），讓 zhuyin 字典只在 worker 裡載入一份。
 */
export interface EngineConfig {
	/** WASM 執行緒數；沒有 cross-origin isolation 時只能 1 */
	threads: number;
}

export type ToWorker =
	| { type: "init", config: EngineConfig, baseUrl: string } |
	/** 合成一段文字（呼叫端已把阿拉伯數字轉成中文） */
	{ type: "synth", id: number, text: string } |
	/** 丟掉還沒開始的合成請求（正在跑的那一個沒辦法中斷） */
	{ type: "cancel", ids: number[] } |
	/** 查逐字注音（顯示用，不需要等模型載入） */
	{ type: "annotate", id: number, texts: string[] };

export interface LoadInfo {
	modelBytes: number;
	/** 模型來自 Cache Storage（沒有重新下載） */
	fromCache: boolean;
	/** 模型有沒有存在 Cache Storage 裡（存不進去時照樣能用，但下次要重新下載） */
	modelCached: boolean;
	fetchMs: number;
	sessionMs: number;
	/** ORT 實際採用的執行緒數 */
	threads: number;
	/** 實際建立的 WASM 記憶體上限（MB）；見 rsbuild.config.ts 的 patchMemoryLimit */
	wasmMaxMb?: number;
}

export type FromWorker =
	| { type: "progress", stage: string, loaded?: number, total?: number } |
	{ type: "ready", info: LoadInfo } |
	{ type: "audio", id: number, samples: Float32Array, sampleRate: number, inferMs: number } |
	/** 每段文字的逐字注音（以 code point 切分，非漢字為空字串） */
	{ type: "annotated", id: number, readings: string[][] } |
	/** stage：init 失敗時的階段代碼（給匿名使用數據，不送 message） */
	/** errorType：失敗原因的分類代碼（network、incomplete、http_404、例外類別名稱等；同樣不含訊息） */
	{ type: "error", id?: number, message: string, stage?: string, errorType?: string };
