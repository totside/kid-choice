/// <reference lib="webworker" />
/**
 * Service Worker：離線快取＋補 COOP/COEP 標頭。
 *
 * 1. **補 COOP/COEP**（取代原本的 public/coi-sw.js）：GitHub Pages 不能自訂標頭，由這裡對同源回應補上，
 *    頁面才會進入 cross-origin isolation（多執行緒 WASM 需要）。**從快取回應的內容也要補**，
 *    否則離線開啟時就失去隔離，所以不用 Workbox 自己的 fetch listener，而是自己接 fetch、
 *    交給 Workbox 的 Router 處理後再統一補標頭。
 *    - COEP 必須用 require-corp：Safari 不支援 credentialless（melo-test 在 iPhone 實測）。
 * 2. **預先快取只放小檔**（HTML、主程式的 JS／CSS、圖示、manifest、g2p 對照表）：
 *    預先快取的檔案實務上會被下載兩次（預先快取自己一次、頁面請求一次），大檔案不適合
 *    （使用者的原則；清單由 scripts/inject-sw.mjs 在建置後注入，大檔案在那裡排除）。
 * 3. **大檔案走實際下載時的 runtime 快取**（CacheFirst）：網址都帶雜湊或版本，內容換了網址就變。
 *    - `static/**`：Rsbuild 輸出（檔名帶雜湊；例如 2.5 MB 的 TTS worker，內含注音字典）
 *    - `ort-<版本>/**`：onnxruntime-web（wasm 約 12 MB）
 *    - `font/*.woff2`：楷體字型切片（檔名帶雜湊，見 tools/web_font.py）
 *    - `lexicon_en.txt`（5 MB，只有選項含英文字母時才用）：檔名不帶版本，所以用 NetworkFirst
 * 4. **語音模型不經過這裡的快取**：worker 自己存在 Cache Storage `kid-choice-models`
 *    （見 tts.worker.ts），SW 只轉送並補標頭，免得存兩份 61 MB。
 *
 * 快取名稱一律加 `kid-choice` 前綴（同一個 origin 由很多專案共用），預設的 suffix 帶 scope，不要覆寫。
 */
import { cacheNames, clientsClaim, setCacheNameDetails } from "workbox-core";
import { ExpirationPlugin } from "workbox-expiration";
import { cleanupOutdatedCaches, PrecacheController, PrecacheRoute } from "workbox-precaching";
import { NavigationRoute, Route, Router } from "workbox-routing";
import { CacheFirst, NetworkFirst } from "workbox-strategies";

import type { PrecacheEntry } from "workbox-precaching";

declare const self: ServiceWorkerGlobalScope & {
	__WB_MANIFEST: (PrecacheEntry | string)[] | undefined;
};

setCacheNameDetails({ prefix: "kid-choice" });

// 建置時由 scripts/inject-sw.mjs 換成實際清單；開發模式不註冊 SW
const manifest = self.__WB_MANIFEST ?? [];

const precache = new PrecacheController();
precache.addToCacheList(manifest);

self.addEventListener("install", event => {
	self.skipWaiting();
	event.waitUntil(precache.install(event));
});
self.addEventListener("activate", event => {
	event.waitUntil(precache.activate(event));
});
clientsClaim();
cleanupOutdatedCaches();

const router = new Router();
const precacheStrategy = precache.strategy;
precacheStrategy.matchOptions = {
	...precacheStrategy.matchOptions,
	ignoreVary: true,
};
router.registerRoute(new PrecacheRoute(precache, {
	// ?debug 等網址參數不影響快取（頁面只有一個）
	ignoreURLParametersMatching: [/.*/],
}));
if(manifest.length) {
	router.registerRoute(new NavigationRoute(precache.createHandlerBoundToURL("index.html")));
}

const scope = new URL(self.registration.scope).pathname;
const runtime = cacheNames.runtime;
const DAY_S = 86400;
/**
 * 比對快取時忽略 Vary：同一個檔案會以不同方式請求（例如 ORT 的膠合程式先被 import()、
 * 再被當成 pthread worker 載入），伺服器的 Vary 標頭會讓快取比對不到，離線時就載不到
 * （2026-12-03 Playwright 離線測試實際遇到）。
 */
const matchOptions: CacheQueryOptions = { ignoreVary: true };

/** 數量與時間上限（舊版留下的檔案不會再被請求，靠這個清掉）；空間不足時優先清掉 */
function expiration(
	maxEntries: number, maxAgeSeconds: number
): ExpirationPlugin {
	return new ExpirationPlugin({
		maxEntries, maxAgeSeconds, purgeOnQuotaError: true,
	});
}

/** 判斷網址是不是 base 底下的某個路徑 */
function under(url: URL, pattern: RegExp): boolean {
	return url.origin === self.location.origin &&
		url.pathname.startsWith(scope) &&
		pattern.test(url.pathname.slice(scope.length));
}

// Rsbuild 輸出（檔名帶雜湊）：每次發布都會留下舊版，用數量與時間上限清掉
router.registerRoute(new Route(
	({ url }) => under(url, /^static\//),
	new CacheFirst({
		cacheName: `${runtime}-static`,
		matchOptions,
		plugins: [expiration(60, 60 * DAY_S)],
	})
));
// onnxruntime-web（目錄名稱帶版本）
router.registerRoute(new Route(
	({ url }) => under(url, /^ort-[^/]+\//),
	new CacheFirst({ cacheName: `${runtime}-ort`, matchOptions })
));
// 楷體字型切片（檔名帶雜湊；字型換了之後舊檔不會再被請求，用時間上限清掉）
router.registerRoute(new Route(
	({ url }) => under(url, /^font\/.+\.woff2$/),
	new CacheFirst({
		cacheName: `${runtime}-font`,
		matchOptions,
		plugins: [expiration(200, 365 * DAY_S)],
	})
));
// 英文詞典（檔名不帶版本）：有網路就拿新的，離線用快取
router.registerRoute(new Route(
	({ url }) => under(url, /^lexicon_en\.txt$/),
	new NetworkFirst({ cacheName: `${runtime}-data`, matchOptions })
));

const ISOLATION_HEADERS: [string, string][] = [
	["Cross-Origin-Opener-Policy", "same-origin"],
	["Cross-Origin-Embedder-Policy", "require-corp"],
	["Cross-Origin-Resource-Policy", "same-origin"],
];

/** 對同源回應補上 COOP/COEP/CORP（包含從快取回應的內容） */
function withIsolationHeaders(res: Response): Response {
	if(res.status === 0 || res.type === "opaque" || res.type === "opaqueredirect") return res;
	const headers = new Headers(res.headers);
	for(const [k, v] of ISOLATION_HEADERS) headers.set(k, v);
	const { status, statusText } = res;
	return new Response(res.body, { status, statusText, headers });
}

/**
 * require-corp 會擋掉 no-cors 的跨網域資源（第三方程式自己插進頁面的 <img>／<script>，例如 gtag）。
 * 改用 CORS、不帶 cookie 重抓，再加上 CORP 交給頁面：對方有 CORS 就能載入（pwa skill 坑 7）。
 * 只有 CORP、沒有 CORS 的資源用 CORS 抓會失敗，這時照原樣再抓一次，由瀏覽器檢查對方的 CORP。
 */
async function refetchCrossOrigin(request: Request): Promise<Response> {
	try {
		const res = await fetch(request.url, { mode: "cors", credentials: "omit" });
		const headers = new Headers(res.headers);
		headers.set("Cross-Origin-Resource-Policy", "cross-origin");
		const { status, statusText } = res;
		return new Response(res.body, { status, statusText, headers });
	} catch {
		return fetch(request);
	}
}

self.addEventListener("fetch", event => {
	const request = event.request;
	if(new URL(request.url).origin !== self.location.origin) {
		// 跨來源：只處理 no-cors 的 GET，其餘（本來就是 CORS 模式）照原樣交給瀏覽器
		if(request.method === "GET" && request.mode === "no-cors") {
			event.respondWith(refetchCrossOrigin(request));
		}
		return;
	}
	if(request.cache === "only-if-cached" && request.mode !== "same-origin") return;
	const routed = router.handleRequest({ event, request });
	event.respondWith((routed ?? fetch(request)).then(withIsolationHeaders));
});
