/**
 * 選擇畫面的全螢幕與橫向鎖定（對應 Android 版 MainActivity 的 applyScreenMode）。
 *
 * - Android 的 Chrome：進入全螢幕後可以鎖定橫向。
 * - iPhone 沒有 Fullscreen API，也不能鎖定方向：要加入主畫面（standalone）才能拿掉網址列，
 *   直向時由選擇畫面提示「請把手機轉成橫向」。
 * - 全部失敗都安靜略過，畫面照樣可以用。
 */

/** ScreenOrientation.lock() 已從 TypeScript 的 DOM 型別拿掉（只有部分瀏覽器支援），這裡自己補 */
type LockableOrientation = ScreenOrientation & {
	lock?: (o: string) => Promise<void>;
};

/** 要在使用者手勢裡呼叫 */
export function enterFullscreen(): void {
	const el = document.documentElement;
	if(document.fullscreenElement || typeof el.requestFullscreen !== "function") return;
	el.requestFullscreen({ navigationUI: "hide" })
		.then(() => (screen.orientation as LockableOrientation).lock?.("landscape"))
		.catch(() => {
			// 不支援或被拒絕：維持一般畫面
		});
}

export function leaveFullscreen(): void {
	try {
		screen.orientation.unlock();
	} catch {
		// 沒有鎖定過
	}
	if(document.fullscreenElement) {
		document.exitFullscreen().catch(() => {
			// 已經離開了
		});
	}
}
