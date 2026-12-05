/**
 * 註冊 Service Worker（src/sw.ts，建置成 service-worker.js）：離線快取＋補 COOP/COEP 標頭。
 * 正式環境（GitHub Pages 不能自訂標頭）靠它進入 cross-origin isolation。
 * 隔離的流程與 melo-test 的 IsolationCard.vue 相同（那邊有 iPhone 實測紀錄）：
 *
 * 1. 頁面已經隔離 → 直接啟動，不等任何東西（新版 SW 在背景安裝，見 watchUpdates）。
 * 2. 沒隔離、但這份文件是我們的 SW 送出的（看**載入當下**的 controller，註冊前就記下）→ 瀏覽器不支援，放棄。
 *    不能看註冊之後的 controller：新版用 skipWaiting 接管後 controller 會變，文件的標頭卻還是舊的
 *    （pwa skill 坑 7，kid-puzzle 在 iPhone 上踩過）。
 * 3. 否則等「這個註冊」的 worker 進入 activated（安裝時會下載預先快取，只有約 1 MB 的小檔），
 *    再重新載入一次，讓頁面帶著補上的標頭重新開啟。
 *    不用 navigator.serviceWorker.ready：同網域有 scope 較大的其他 SW 時，ready 可能直接回傳那個註冊，
 *    結果在我們的 SW 接手前就重新載入。
 *    最多自動重新載入 MAX_RELOADS 次；計數只在 RELOAD_WINDOW_MS 內有效（之前失敗過的分頁，之後還能再試）。
 * 4. 還是不行就放棄，以單執行緒跑（不隔離時 Safari 也建得起共享 WASM 記憶體，iPhone 16 單緒短句 RTF 約 0.25）。
 *
 * 開發時由 dev server 直接送標頭，不註冊 SW（見 rsbuild.config.ts）。
 */
import { ref } from "vue";

const MAX_RELOADS = 2;
/** sessionStorage 的 key（同一個 origin 底下所有專案共用，要加專案前綴） */
const RELOAD_KEY = "kid-choice:coi-reloads";
const RELOAD_WINDOW_MS = 15000;
/** 回到前景時檢查新版的最短間隔 */
const UPDATE_CHECK_INTERVAL_MS = 60 * 60 * 1000;

/** 新版的 SW 已經接手：頁面要重新載入才會用新版（設定畫面顯示提示） */
export const updateReady = ref(false);

function readReloads(): number {
	try {
		const saved = JSON.parse(sessionStorage.getItem(RELOAD_KEY) ?? "null") as { n: number, at: number } | null;
		return saved && Date.now() - saved.at < RELOAD_WINDOW_MS ? saved.n : 0;
	} catch {
		return 0;
	}
}

function writeReloads(n: number): void {
	try {
		const value = JSON.stringify({ n, at: Date.now() });
		sessionStorage.setItem(RELOAD_KEY, value);
	} catch {
		// 無痕模式等存不了：最多就是少了防止無窮重新載入的計數
	}
}

function whenActivated(reg: ServiceWorkerRegistration): Promise<ServiceWorker> {
	return new Promise((resolve, reject) => {
		const worker = reg.installing ?? reg.waiting ?? reg.active;
		if(!worker) {
			reject(new Error("註冊後找不到 Service Worker"));
			return;
		}
		if(worker.state === "activated") {
			resolve(worker);
			return;
		}
		worker.addEventListener("statechange", () => {
			if(worker.state === "activated") resolve(worker);
		});
	});
}

/**
 * 新版的偵測：SW 設了 skipWaiting＋clientsClaim，新版裝好就會接手（controllerchange）。
 * 已經在用的頁面不自動重新載入（家長可能正在輸入），改在設定畫面提示。
 * 已安裝的 PWA 不一定會在需要時檢查新版，所以回到前景時也主動檢查（最多每小時一次）。
 */
function watchUpdates(
	reg: ServiceWorkerRegistration, hadController: boolean
): void {
	navigator.serviceWorker.addEventListener("controllerchange", () => {
		if(hadController) updateReady.value = true;
	});
	let lastCheck = Date.now();
	document.addEventListener("visibilitychange", () => {
		if(document.visibilityState !== "visible" || Date.now() - lastCheck < UPDATE_CHECK_INTERVAL_MS) return;
		lastCheck = Date.now();
		reg.update().catch(() => {
			// 離線時檢查不了，下次再說
		});
	});
}

/**
 * 註冊 SW 並確保 cross-origin isolation。回傳 false 表示這次要重新載入頁面（呼叫端不要再繼續初始化）。
 * 任何錯誤都當成放棄隔離，照常啟動。
 */
export async function ensureIsolation(): Promise<boolean> {
	if(!import.meta.env.PROD || !("serviceWorker" in navigator)) return true;
	try {
		const base = import.meta.env.BASE_URL;
		const swUrl = new URL(`${base}service-worker.js`, location.href).href;
		// 這份文件是不是由我們的 SW 送出的：要看「載入當下」的 controller，所以在註冊之前就記下來。
		// 註冊之後新版 SW 可能用 skipWaiting 直接接管，controller 變了，但文件的標頭仍是載入時那個給的。
		const sw = navigator.serviceWorker;
		const servedByOurs = sw.controller?.scriptURL === swUrl;
		const reg = await sw.register(swUrl, { scope: base });
		watchUpdates(reg, servedByOurs);
		// 已隔離：不必等（可能有新版在背景安裝）
		if(globalThis.crossOriginIsolated) {
			writeReloads(0);
			return true;
		}
		// 文件已經是我們的 SW 送出的卻沒隔離：瀏覽器不支援，重新載入也沒用
		if(servedByOurs) return true;
		await whenActivated(reg);
		const reloads = readReloads();
		if(reloads >= MAX_RELOADS) return true;
		writeReloads(reloads + 1);
		location.reload();
		return false;
	} catch {
		return true;
	}
}
