<template>
	<SetupScreen
		v-if="screen === 'setup'"
		v-model:options="options"
		@start="onStart"
		@fill="onFill"
	/>
	<ChoiceScreen
		v-else
		:options="chosen"
		@finish="onFinish"
		@tap="onTap"
	/>
	<HintDialog :open="pendingHint !== null" @continue="onHintContinue"/>
	<DialogHost/>
	<div v-if="toastMessage" class="toast-box">
		<div class="toast-msg">{{ toastMessage }}</div>
	</div>
</template>

<script setup lang="ts">
	import { onBeforeUnmount, ref, watch } from "vue";

	import ChoiceScreen from "./components/ChoiceScreen.vue";
	import DialogHost from "./components/DialogHost.vue";
	import HintDialog from "./components/HintDialog.vue";
	import SetupScreen from "./components/SetupScreen.vue";
	import { logChoiceEnd, logChoiceStart, logOptionTap, logScreenView } from "./analytics";
	import { enterFullscreen, leaveFullscreen } from "./fullscreen";
	import { dismissChoiceHint, recordHistory, store } from "./storage";
	import { toastMessage } from "./toast";
	import { annotate, prewarm, prune, stopSpeaking, unlockAudio } from "./tts/engine";

	import type { OptionSource } from "./analytics";
	import type { ChoiceOption } from "./types";

	const screen = ref<"setup" | "choice">("setup");
	/** 設定畫面正在編輯的選項 */
	const options = ref<string[]>(["", ""]);
	/** 進入選擇畫面的選項（含逐字注音） */
	const chosen = ref<ChoiceOption[]>([]);
	/** 首次進入選擇畫面前的操作提示：非 null 時顯示，內容為待進入的選項 */
	const pendingHint = ref<string[] | null>(null);

	// 設定畫面跟隨系統深淺色；選擇畫面固定淺色（與 Android 版相同）
	const darkQuery = matchMedia("(prefers-color-scheme: dark)");
	function applyTheme(): void {
		const dark = screen.value === "setup" && darkQuery.matches;
		document.documentElement.dataset.bsTheme = dark ? "dark" : "light";
	}
	darkQuery.addEventListener("change", applyTheme);
	onBeforeUnmount(() => darkQuery.removeEventListener("change", applyTheme));
	watch(screen, applyTheme, { immediate: true });

	// 匿名使用數據用的統計（只記數量與方式，不記文字；與 Android 版的 KidChoiceApp.kt 相同）：
	// 這組選項最後一次整組填入的來源、是否用過「一口氣唸全部」，以及選擇畫面的輪次、開始時間、點選次數
	let optionSource: OptionSource = "manual";
	let usedBulkVoice = false;
	let roundIndex = 0;
	let choiceStartedAt = 0;
	let tapCount = 0;
	watch(screen, s => logScreenView(s), { immediate: true });

	/** 設定畫面整組填入選項（套用常用／歷史，或一口氣唸全部） */
	function onFill(source: OptionSource, bulk: boolean): void {
		optionSource = source;
		usedBulkVoice = bulk;
	}

	function onTap(slot: number): void {
		tapCount++;
		logOptionTap(slot + 1, chosen.value.length);
	}

	/** 按「開始選擇」（在 click 裡呼叫）：首次先顯示操作提示，之後直接進入 */
	function onStart(confirmed: string[]): void {
		// 在手勢裡解鎖音訊，之後選擇畫面點選時才能直接出聲
		unlockAudio();
		if(store.choiceHintDismissed) enterChoice(confirmed);
		else pendingHint.value = confirmed;
	}

	function onHintContinue(dontShowAgain: boolean): void {
		const confirmed = pendingHint.value;
		pendingHint.value = null;
		if(dontShowAgain) dismissChoiceHint();
		if(confirmed) enterChoice(confirmed);
	}

	/** 真正進入選擇畫面：記錄歷史、預先合成語音、算注音、切畫面。要在手勢裡呼叫（全螢幕需要） */
	async function enterChoice(confirmed: string[]): Promise<void> {
		unlockAudio();
		enterFullscreen();
		roundIndex++;
		tapCount = 0;
		choiceStartedAt = performance.now();
		logChoiceStart({
			optionCount: confirmed.length,
			source: optionSource,
			shuffle: store.shuffleEnabled,
			bulkVoice: usedBulkVoice,
			roundIndex,
		});
		recordHistory(confirmed);
		stopSpeaking();
		// 清掉不在這次選項裡的舊語音快取，重疊的沿用；接著背景合成這次的選項，點選時就能直接播
		prune(confirmed);
		prewarm(confirmed);
		let readings: string[][];
		try {
			readings = await annotate(confirmed);
		} catch {
			// 查不到注音就只顯示字（照樣可以朗讀）
			readings = confirmed.map(t => [...t].map(() => ""));
		}
		chosen.value = confirmed.map((text, i) => ({
			text,
			chars: [...text].map((char, j) => ({ char, zhuyin: readings[i][j] ?? "" })),
		}));
		screen.value = "choice";
	}

	/** 向左滑結束：回到設定畫面並清空選項，準備下一組 */
	function onFinish(): void {
		logChoiceEnd({
			durationSec: Math.round((performance.now() - choiceStartedAt) / 1000),
			tapCount,
			optionCount: chosen.value.length,
			roundIndex,
		});
		// 下一組從空白的手動輸入開始
		optionSource = "manual";
		usedBulkVoice = false;
		stopSpeaking();
		leaveFullscreen();
		options.value = ["", ""];
		chosen.value = [];
		screen.value = "setup";
	}
</script>

<style scoped>
	.toast-box {
		position: fixed;
		left: 0;
		right: 0;
		bottom: calc(1.5rem + env(safe-area-inset-bottom));
		display: flex;
		justify-content: center;
		pointer-events: none;
		z-index: 2000;
	}

	.toast-msg {
		background: rgba(33, 37, 41, 0.92);
		color: #fff;
		padding: 0.6rem 1.1rem;
		border-radius: 1.5rem;
		max-width: 90vw;
	}
</style>
