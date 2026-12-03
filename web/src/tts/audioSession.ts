/**
 * iOS 靜音開關：把 Audio Session 設成 "playback"，靜音模式下 Web Audio 照樣出聲。
 *
 * - iOS Safari 預設把 Web Audio 放在 ambient 類別，靜音開關打開時就沒聲音。
 *   設成 "playback" 後改走媒體播放的通道（melo-test 2026-12-03 在 iOS 16 實機確認有效），
 *   代價是會暫停其他 App 正在播的音樂。
 * - 要在建立 AudioContext 之前設定，所以 App 一啟動就呼叫。
 * - 沒有這個 API 的瀏覽器（Android、桌機）什麼都不做。
 * - TypeScript 內建型別與 npm 上都沒有這個 API 的宣告，這裡只宣告用到的部分
 *   （做法同 melo-test 的 web/src/audioSession.ts）。
 */
interface AudioSession extends EventTarget {
	type: "auto" | "playback" | "transient" | "transient-solo" | "ambient" | "play-and-record";
}

declare global {
	interface Navigator {
		readonly audioSession?: AudioSession;
	}
}

export function usePlaybackAudioSession(): void {
	const session = navigator.audioSession;
	if(!session) return;
	try {
		session.type = "playback";
	} catch {
		// 設定失敗就維持預設（最多是靜音模式下沒聲音）
	}
}
