/**
 * 平台判斷：自家語音模型只在 iOS 18 以上（與同世代的其他瀏覽器）跑（語音模型固定用 adaptive 版）。
 * 判斷為太舊時改用系統語音（2026-12-03 使用者決定先不擋，之後再決定要不要擋）。
 * 做法同 melo-test 的 web/src/platform.ts：
 *
 * - iOS 17 以下跑 adaptive 模型太慢（iPhone 12／iOS 17 短句 RTF 1.35），
 *   iOS 16 連建立 session 都會讓分頁崩潰。台灣 iOS 流量中 18 以上約佔 93.5%。
 * - 用功能偵測而不是 User-Agent：Safari 26 起 UA 裡的 iOS 版本被凍結在 18.x。
 *   判斷依據是 CSS `content-visibility`：Safari 從 18.0 才支援，
 *   Chrome 85、Firefox 125、Samsung Internet 14 起都支援，所以實際上只會擋到舊版 Safari
 *   （iOS 上所有瀏覽器都是 WebKit，一樣受 iOS 版本限制）。
 * - 系統語音的讀音與字旁注音不一定一致，所以設定畫面會提示使用者。
 */

/**
 * 是不是 iPhone／iPad。iOS 上所有瀏覽器都是 WebKit（Safari 的核心），也都用同一套系統鍵盤。
 * iPadOS 預設以桌面版網站模式開啟，UA 會假裝成 Mac，所以另外用「Mac 但有觸控」判斷。
 */
export function isIOS(): boolean {
	if(/iPhone|iPad|iPod/.test(navigator.userAgent)) return true;
	return /Macintosh/.test(navigator.userAgent) && navigator.maxTouchPoints > 1;
}

/** 能不能跑自家語音模型 */
export function isSupported(): boolean {
	return typeof CSS !== "undefined" && CSS.supports("content-visibility", "auto") &&
		typeof WebAssembly !== "undefined" && typeof Worker !== "undefined";
}
