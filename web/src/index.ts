import "bootstrap/dist/css/bootstrap.min.css";
import "bootstrap-icons/font/bootstrap-icons.min.css";
import "./style.css";

import { createApp } from "vue";

import { initAnalytics } from "./analytics";
import App from "./App.vue";
import { ensureIsolation } from "./coi";
import { isSupported } from "./platform";
import { usePlaybackAudioSession } from "./tts/audioSession";
import { startEngine } from "./tts/engine";

async function main(): Promise<void> {
	// iOS 靜音開關：要在建立 AudioContext 之前設定
	usePlaybackAudioSession();
	// 正式環境要先進入 cross-origin isolation（多執行緒 WASM），必要時會重新載入頁面
	if(!await ensureIsolation()) return;
	initAnalytics();
	// 與 Android 版相同：App 一啟動就在背景載入語音引擎；跑不動模型的舊瀏覽器改用系統語音
	startEngine(isSupported() ? "model" : "system");
	createApp(App).mount("#app");
}

await main();
