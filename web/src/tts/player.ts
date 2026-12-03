/**
 * Web Audio 播放：一次只播一段，播新的會先停掉舊的（與 Android 版點另一個選項時的行為相同）。
 *
 * iOS 的限制：
 * - AudioContext 要在使用者手勢（click、touchend、pointerup）裡建立或恢復，見 {@link unlock}。
 *   本 App 在設定畫面按「開始選擇」時解鎖，之後每次點選選項也會順便恢復一次
 *   （切到背景再回來時，iOS 可能把 AudioContext 暫停或中斷）。
 * - 靜音開關：在建立 AudioContext 前把 navigator.audioSession.type 設成 "playback"，
 *   見 audioSession.ts。
 */
export class Player {
	private ctx: AudioContext | null = null;
	private source: AudioBufferSourceNode | null = null;

	/**
	 * 要在使用者手勢的處理函式裡**同步**呼叫（第一個 await 之前）：
	 * 手機瀏覽器要求在手勢中建立或恢復 AudioContext。
	 */
	unlock(): void {
		this.ctx ??= new AudioContext({ latencyHint: "interactive" });
		if(this.ctx.state !== "running") {
			this.ctx.resume().catch(() => {
				// 不在手勢中呼叫時會失敗，下一次點選再試
			});
		}
	}

	play(samples: Float32Array, sampleRate: number): void {
		this.stop();
		const ctx = this.ctx;
		if(!ctx) return;
		const buf = ctx.createBuffer(1, samples.length, sampleRate);
		buf.copyToChannel(samples as Float32Array<ArrayBuffer>, 0);
		const src = ctx.createBufferSource();
		src.buffer = buf;
		src.connect(ctx.destination);
		src.onended = () => {
			if(this.source === src) this.source = null;
		};
		src.start();
		this.source = src;
	}

	stop(): void {
		const src = this.source;
		this.source = null;
		if(!src) return;
		src.onended = null;
		try {
			src.stop();
		} catch {
			// 已經停了
		}
	}
}
