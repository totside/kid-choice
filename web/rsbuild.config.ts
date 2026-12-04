import { statSync } from "node:fs";
import { defineConfig } from "@rsbuild/core";
import { pluginVue } from "@rsbuild/plugin-vue";

import type { RsbuildConfig } from "@rsbuild/core";

/** output.copy 陣列裡的一個項目 */
type CopyPattern = Exclude<
	NonNullable<NonNullable<RsbuildConfig["output"]>["copy"]>,
	{ patterns: unknown }
>[number];

const BASE = "/kid-choice/";
/** 模型與 g2p 檔：直接引用 App 的 assets（相對於 web/） */
const MODEL_DIR = "../app/src/main/assets/taiwan-tts";
const PORT = Number(process.env.PORT || 5360);

/**
 * WASM 記憶體上限的候選值（頁，一頁 64 KB），由大到小逐一嘗試：2 GB、1 GB、768 MB、512 MB。
 * （複製自 melo-test 的 web/rsbuild.config.ts，那邊有完整的實測紀錄。）
 *
 * ORT 的膠合程式固定建立上限 65536 頁（4 GB）的共享記憶體。共享記憶體在建立時就向系統保留
 * 「上限」那麼大的位址空間，太大時某些 Safari 會直接丟 RangeError: Out of memory，
 * 實機上連 1 GB 都可能不行，所以改成由大到小試，用第一個建得起來的。模型實際約用 350 MB。
 * ORT 是現成的建置檔，所以在複製時改寫膠合程式；.wasm 宣告的上限仍是 4 GB，給它比較小的記憶體是合法的。
 */
const WASM_MAX_PAGES = [32768, 16384, 12288, 8192];
const PAGE = 65536;

/**
 * 改寫膠合程式的記憶體建立方式。採用的上限（頁）記在 globalThis.__kidChoiceWasmMaxPages。
 * 找不到預期的字串就讓建置失敗（代表 ORT 升級後寫法變了）。
 */
function patchMemoryLimit(content: Buffer, file: string): string {
	const src = content.toString("utf8");
	const create = "new WebAssembly.Memory({initial:256,maximum:65536,shared:!0})";
	// getHeapMax() 與擴充記憶體時的上限（65535 頁）
	const heapMax = String(65535 * PAGE);
	if(src.split(create).length !== 2 || !src.includes(heapMax)) {
		throw new Error(`${file}：找不到預期的記憶體上限寫法，請重新檢查 patchMemoryLimit`);
	}
	const last = WASM_MAX_PAGES[WASM_MAX_PAGES.length - 1];
	const fallback = `(()=>{for(const p of [${WASM_MAX_PAGES.join(",")}]){try{` +
		"const m=new WebAssembly.Memory({initial:256,maximum:p,shared:!0});" +
		`globalThis.__kidChoiceWasmMaxPages=p;return m}catch(e){if(p===${last})throw e}}})()`;
	// heap 上限用最大的候選值：實際上限比較小時，擴充失敗會被膠合程式接住，當成配置失敗處理
	return src
		.replace(create, fallback)
		.replaceAll(heapMax, String(WASM_MAX_PAGES[0] * PAGE));
}

/** 複製 onnxruntime-web 的檔案；膠合程式（ort-wasm-*.mjs）要改寫記憶體上限，其餘原樣複製 */
/**
 * ORT 檔案的目錄（相對於 base）。目錄名稱帶版本：Service Worker 對它用「先看快取」，
 * 換版本時網址跟著變，就不會讀到舊的。src/tts/tts.worker.ts 用 ORT_DIR 讀取。
 */
const ORT_DIR = "ort-1.23.2/";

function ortFiles(files: string[]): CopyPattern[] {
	return files.map(f => ({
		from: `node_modules/onnxruntime-web/dist/${f}`,
		to: ORT_DIR,
		toType: "dir" as const,
		...f.startsWith("ort-wasm-") && f.endsWith(".mjs") ?
			{ transform: (c: Buffer) => patchMemoryLimit(c, f) } :
			{},
	}));
}

export default defineConfig({
	plugins: [pluginVue()],
	source: {
		define: {
			ORT_DIR: JSON.stringify(ORT_DIR),
			// 模型的實際大小：下載進度與完整性檢查用（伺服器用 gzip 傳時 Content-Length 不準）
			MODEL_BYTES: String(statSync(`${MODEL_DIR}/model.onnx`).size),
		},
	},
	environments: {
		// 主程式（Vue app＋HTML）
		web: {
			source: { entry: { index: "./src/index.ts" } },
			html: { template: "./index.html", title: "童行選一選" },
			output: {
				target: "web",
				// onnxruntime-web 不交給 bundler，原樣複製到 <base>/<ORT_DIR> 再動態載入：
				// 多執行緒時 Emscripten 要用自己的網址另開 pthread worker，
				// 打包後的 chunk 會讓它找不到自己。
				// 版本固定 1.23.2：1.24.1 起在 iOS Safari 上建 session 會隨機出錯
				// （見 melo-test 的 web/src/tts/ortVersions.ts）。
				copy: ortFiles([
					"ort.wasm.min.mjs",
					"ort-wasm-simd-threaded.mjs",
					"ort-wasm-simd-threaded.wasm",
				]),
			},
		},
		// Service Worker：固定檔名、輸出到根目錄（scope 才會涵蓋整個 base）
		sw: {
			source: { entry: { "service-worker": "./src/sw.ts" } },
			output: {
				target: "web-worker",
				filenameHash: false,
				distPath: { root: "dist", js: "" },
			},
		},
	},
	server: {
		base: BASE,
		// 只聽本機：對外一律經過 tunnel-gateway（由它負責驗證）
		host: "127.0.0.1",
		port: PORT,
		strictPort: true,
		// 開發時由伺服器直接送 COOP/COEP（多執行緒 WASM 需要 cross-origin isolation）。
		// 正式環境（GitHub Pages 不能自訂標頭）改由 Service Worker 補上，見 src/sw.ts。
		setup: ({ action, server }) => {
			if(action !== "dev") return;
			server.middlewares.use((_req, res, next) => {
				res.setHeader("Cross-Origin-Opener-Policy", "same-origin");
				res.setHeader("Cross-Origin-Embedder-Policy", "require-corp");
				next();
			});
		},
		// 模型檔不壓縮：本來就壓不太小，即時 gzip 又慢，還會拿掉 Content-Length（下載進度要用）
		compress: {
			filter: req => !/\.(onnx|wasm|woff2)(\?|$)/.test(req.url ?? ""),
		},
		publicDir: [
			// 模型與 g2p 檔直接引用 App 的 assets，不另存一份；網址為 <base>/<檔名>
			{ name: MODEL_DIR },
			// 網頁自己的靜態檔（manifest、圖示）
			{ name: "public" },
			// tools/web_font.py 產生的字型切片（<base>/font/）
			{ name: "generated" },
		],
	},
	dev: {
		// HMR 與 lazy compilation 的端點要在 base 底下，gateway 才會轉發
		client: { path: `${BASE}rsbuild-hmr` },
		lazyCompilation: { imports: true, entries: false, prefix: `${BASE}lazy-compilation-using-` },
	},
});
