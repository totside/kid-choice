// 建置後把 dist/ 的檔案清單注入 Service Worker（取代 self.__WB_MANIFEST）。
// 只預先快取小檔：預先快取的檔案實務上會被下載兩次（預先快取自己一次、頁面請求一次），
// 大檔案改由 SW 在實際下載時快取（見 src/sw.ts）。
import { fileURLToPath } from "node:url";

import { injectManifest } from "workbox-build";

const dist = fileURLToPath(new URL("../dist", import.meta.url));
const sw = `${dist}/service-worker.js`;
const MB = 1048576;

const { count, size, warnings } = await injectManifest({
	swSrc: sw,
	swDest: sw,
	globDirectory: dist,
	globPatterns: ["**/*"],
	globIgnores: [
		"service-worker.js",
		"**/*.map",
		"**/*.LICENSE.txt",
		// 語音模型：worker 自己存在 Cache Storage（kid-choice-models）
		"model.onnx",
		// 以下由 SW 在實際下載時快取
		"lexicon_en.txt",
		"ort-*/**",
		"font/*.woff2",
		"static/js/async/**",
	],
	// 保險：其餘超過 1 MB 的檔案也不預先快取（會出現在 warnings）
	maximumFileSizeToCacheInBytes: MB,
	// 檔名已含雜湊的資源不必再加 revision
	dontCacheBustURLsMatching: /^static\/.+\.[0-9a-f]{8,}\./,
});

for(const w of warnings) console.warn(`⚠️ ${w}`);
console.log(`Service Worker 預先快取：${count} 個檔案，共 ${(size / MB).toFixed(2)} MB`);
