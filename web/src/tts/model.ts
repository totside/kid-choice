/// <reference lib="webworker" />
/**
 * 語音模型的下載與快取（在 TTS worker 裡執行）。
 *
 * - Cache Storage 有、而且跟伺服器上的版本相同就用快取，否則下載並存進快取。
 *   版本以 HEAD 的 ETag／Last-Modified／Content-Length 判斷，換過模型會自動重新下載；
 *   HEAD 失敗（例如離線）時直接用快取。
 * - **Cache Storage 不能用也照樣啟動**（開不了、讀不出來、存不進去：儲存空間不足、無痕模式等），
 *   只是下次開啟要重新下載。2026-12-05 GA 顯示約一成的 iPhone 在取得模型的階段失敗，
 *   當時快取寫入失敗會讓整個引擎啟動失敗（模型其實已經下載好了）。
 * - 下載中斷或大小不符時自動重試一次；大小不符的檔案不存進快取（否則之後每次都讀到壞檔）。
 * - 檔案大小用建置時記下的 MODEL_BYTES，不看 Content-Length：GitHub Pages 會用 gzip 傳模型
 *   （61 MB → 49 MB），這時 Content-Length 是壓縮後的大小，進度與完整性都對不上。
 */

/** Cache Storage 的名稱：同一個 origin 由所有專案共用，要加專案前綴 */
const MODEL_CACHE = "kid-choice-models";
const VERSION_HEADER = "x-kid-choice-version";
/** 下載進度回報的最短間隔 */
const PROGRESS_INTERVAL_MS = 100;

export interface ModelBytes {
	bytes: ArrayBuffer;
	fromCache: boolean;
	/** 模型有沒有存在 Cache Storage 裡（沒有的話下次開啟要重新下載） */
	cached: boolean;
}

/** 回報進度：階段名稱（顯示在畫面上），下載時另有已下載與總大小 */
export type Progress = (stage: string, loaded?: number, total?: number) => void;

/**
 * 載入失敗的原因分類（給匿名使用數據的 error_type；只有代碼，不含訊息）：
 * network（連線失敗或下載中斷）、incomplete（大小不符）、http_<狀態碼>、
 * out_of_memory（配置不了緩衝區）。
 */
export class LoadError extends Error {
	constructor(message: string, readonly reason: string) {
		super(message);
	}
}

/** 錯誤的分類代碼：自己丟的用 reason，其餘用例外的類別名稱（TypeError、RangeError 等） */
export function errType(err: unknown): string {
	if(err instanceof LoadError) return err.reason;
	return err instanceof Error ? err.name : "unknown";
}

function errText(err: unknown): string {
	return err instanceof Error ? err.message : String(err);
}

function versionOf(res: Response): string {
	const h = res.headers;
	return [h.get("etag"), h.get("last-modified"), h.get("content-length")].join("|");
}

interface Opened {
	cache: Cache | null;
	cached: Response | undefined;
}

async function openCache(url: string): Promise<Opened> {
	try {
		const cache = await caches.open(MODEL_CACHE);
		return { cache, cached: await cache.match(url) };
	} catch {
		return { cache: null, cached: undefined };
	}
}

/** 伺服器上的版本；查不到（離線）時回傳 null */
async function remoteVersion(url: string): Promise<string | null> {
	try {
		const head = await fetch(url, { method: "HEAD", cache: "no-store" });
		return head.ok ? versionOf(head) : null;
	} catch {
		return null;
	}
}

/**
 * 取得模型檔。
 * @param force 一律重新下載（快取的檔案壞了）
 */
export async function fetchModel(
	url: string, progress: Progress, force = false
): Promise<ModelBytes> {
	const { cache, cached } = await openCache(url);
	const version = await remoteVersion(url);
	const cachedVersion = cached?.headers.get(VERSION_HEADER);
	const same = version === null || cachedVersion === version;
	if(cached && !force && same) {
		progress("讀取語音模型");
		try {
			const bytes = await cached.arrayBuffer();
			return { bytes, fromCache: true, cached: true };
		} catch {
			// 快取讀不出來：重新下載
		}
	}

	let result: Downloaded;
	try {
		result = await download(url, progress);
	} catch(err) {
		const reason = err instanceof LoadError ? err.reason : "";
		if(reason !== "network" && reason !== "incomplete") throw err;
		progress("重新下載語音模型");
		result = await download(url, progress);
	}
	const tag = version ?? result.version;
	const saved = await save(cache, url, result.bytes, tag);
	return { bytes: result.bytes.buffer, fromCache: false, cached: saved };
}

/** 存進快取（同一個網址，put 會直接取代舊的模型）；存不進去回傳 false，這次照樣使用 */
async function save(
	cache: Cache | null, url: string,
	bytes: Uint8Array<ArrayBuffer>, version: string
): Promise<boolean> {
	if(!cache) return false;
	try {
		await cache.put(url, new Response(bytes, {
			headers: {
				"content-type": "application/octet-stream",
				[VERSION_HEADER]: version,
			},
		}));
		return true;
	} catch {
		return false;
	}
}

interface Downloaded {
	bytes: Uint8Array<ArrayBuffer>;
	version: string;
}

/** 下載整個模型並確認大小；失敗時丟出帶原因分類的 LoadError */
async function download(url: string, progress: Progress): Promise<Downloaded> {
	let res: Response;
	try {
		res = await fetch(url, { cache: "no-store" });
	} catch(err) {
		throw new LoadError(`下載語音模型失敗：${errText(err)}`, "network");
	}
	if(!res.ok || !res.body) {
		throw new LoadError(`下載語音模型失敗：HTTP ${res.status}`, `http_${res.status}`);
	}
	const total = MODEL_BYTES;
	let bytes: Uint8Array<ArrayBuffer>;
	try {
		bytes = await readBody(res.body, total, progress);
	} catch(err) {
		// RangeError：配置不了 61 MB 的緩衝區（記憶體不足）；其餘是下載到一半斷線
		const reason = err instanceof RangeError ? "out_of_memory" : "network";
		throw new LoadError(`下載語音模型失敗：${errText(err)}`, reason);
	}
	// 下載中斷時串流可能「正常結束」但只讀到一部分
	if(bytes.byteLength !== total) {
		const size = `${bytes.byteLength} / ${total} bytes`;
		throw new LoadError(`語音模型下載不完整（${size}），請確認網路連線後重新整理`, "incomplete");
	}
	return { bytes, version: versionOf(res) };
}

/**
 * 讀完下載串流並回報進度。直接寫進預先配置的緩衝區，
 * 不必先存小塊再合併（合併的瞬間會有兩份，低記憶體裝置吃不消）。
 * 讀到的資料比 total 多時，多出來的部分另外存起來再合併（大小不符，呼叫端會當成不完整）。
 */
async function readBody(
	body: ReadableStream<Uint8Array>, total: number, progress: Progress
): Promise<Uint8Array<ArrayBuffer>> {
	const reader = body.getReader();
	const bytes = new Uint8Array(total);
	const extra: Uint8Array[] = [];
	let loaded = 0;
	let filled = 0;
	let lastPost = 0;
	for(;;) {
		const { done, value } = await reader.read();
		if(done) break;
		if(!extra.length && filled + value.byteLength <= total) {
			bytes.set(value, filled);
			filled += value.byteLength;
		} else {
			extra.push(value);
		}
		loaded += value.byteLength;
		const now = performance.now();
		if(now - lastPost > PROGRESS_INTERVAL_MS) {
			lastPost = now;
			progress("下載語音模型", loaded, total);
		}
	}
	if(filled === total && !extra.length) return bytes;
	const all = new Uint8Array(loaded);
	all.set(bytes.subarray(0, filled));
	let off = filled;
	for(const c of extra) {
		all.set(c, off);
		off += c.byteLength;
	}
	return all;
}
