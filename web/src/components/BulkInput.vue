<template>
	<div
		ref="overlayEl"
		class="bulk-overlay"
		:class="{ open }"
		@click.self="close"
	>
		<div class="bulk-box card shadow">
			<div class="card-body">
				<h5 class="card-title mb-2">一口氣唸全部</h5>
				<p class="small text-body-secondary mb-2">
					請按鍵盤上的<i class="bi bi-mic-fill mx-1"/>用說的輸入，每說完一個選項停一下，就會自動分開。
					也可以直接打字，用空白或標點分開。
				</p>
				<textarea
					ref="textEl"
					:value="text"
					class="form-control bulk-text"
					rows="3"
					autocomplete="off"
					@input="onInput"
					@compositionend="onCompositionEnd"
				/>
				<div class="mt-2 small">
					<template v-if="segments.length">
						<span class="text-body-secondary me-1">會分成：</span>
						<span
							v-for="(s, i) in segments"
							:key="i"
							class="badge me-1 mb-1 fs-6 fw-normal"
							:class="i < MAX_OPTIONS ? 'text-bg-primary' : 'text-bg-secondary text-decoration-line-through'"
						>{{ s }}</span>
						<div v-if="segments.length > MAX_OPTIONS" class="text-body-secondary">
							最多 {{ MAX_OPTIONS }} 個，後面的不會用到
						</div>
					</template>
					<span v-else class="text-body-secondary">還沒有內容</span>
				</div>
				<pre v-if="DEBUG" class="debug small mt-2 mb-0">{{ log.join("\n") }}</pre>
				<div class="d-flex justify-content-end gap-2 mt-3">
					<button type="button" class="btn btn-outline-secondary" @click="close">取消</button>
					<button
						type="button"
						class="btn btn-primary"
						:disabled="!segments.length"
						@click="apply"
					>
						完成
					</button>
				</div>
			</div>
		</div>
	</div>
</template>

<script setup lang="ts">
	import { computed, ref, useTemplateRef } from "vue";

	import { MAX_OPTIONS } from "../types";

	/**
	 * 「一口氣唸全部」：跳出一個輸入框，請使用者用輸入法（鍵盤）的語音輸入。
	 *
	 * 2026-12-03 起取代 Web Speech API：iPhone 從主畫面開啟的 PWA 裡 SpeechRecognition 完全不會動
	 * （WebKit 已知問題），而網頁版的主要使用者就是 iPhone。
	 *
	 * 分段方式：依時間判斷。輸入法的語音輸入是邊說邊一小段一小段送字（同一個詞也可能拆成好幾次送），
	 * 所以不能把每次輸入都當成一段（2026-12-03 使用者在 iPhone 實測，單詞會被拆開）。
	 * 改成：文字兩次變長之間隔了超過 GAP_MS，就在前一次的結尾切一段（使用者在選項之間停頓了）。
	 * 組字中的更新也算：Android 的三星輸入法會把整段語音放在組字中，直到最後才確定，
	 * 只看「確定的輸入」會整段變成一個選項（2026-12-03 使用者實測）。
	 * 所以不用 v-model（Vue 的 v-model 在組字中不更新），每個 input 事件都直接讀輸入框的值。
	 * 組字中文字變短（輸入法修正用字）時不拿掉分段點，只有確定的刪除才拿掉，免得修正時把分段點弄丟。
	 * 另外也依標點與空白切開（輸入法可能自動加標點，使用者也可能直接打字）。
	 * 刪除文字時，刪掉的範圍內的分段點一併拿掉。
	 *
	 * 各家輸入法送事件的方式不一定相同（例如會不會邊說邊更新、用不用組字），
	 * 網址加上 ?debug 會在框下顯示事件紀錄，方便實機確認。
	 *
	 * **只開放 iPhone／iPad**（2026-12-03 使用者決定，見 SetupScreen.vue 的 BULK_INPUT）：
	 * iOS 系統輸入法實測可用；Android 的三星輸入法在組字中更新的節奏完全沒有規律，依時間分段做不出一致的體驗，
	 * 而 Android 使用者原則上會用原生 App。組字中的計時邏輯保留著，日後要再試其他平台時可以沿用。
	 */
	const emit = defineEmits<{ apply: [segments: string[]] }>();

	const DEBUG = new URLSearchParams(location.search).has("debug");
	const SEPARATORS = /[\s，,、。．.；;！!？?]+/;
	/**
	 * 文字兩次變長間隔超過這麼久就切一段。沿用 Web Speech API 版實測的值（300、450 ms 會把一個選項切成兩半，
	 * 600 ms 要停太久）；iPhone 系統輸入法實測可用（?debug 會顯示每次輸入的間隔）。
	 */
	const GAP_MS = 500;

	const overlayEl = useTemplateRef<HTMLDivElement>("overlayEl");
	const textEl = useTemplateRef<HTMLTextAreaElement>("textEl");
	const open = ref(false);
	const text = ref("");
	/** 分段點：每一段結尾在 text 裡的位置 */
	const boundaries = ref<number[]>([]);
	const log = ref<string[]>([]);
	let lastLen = 0;
	/** 上一次內容變動的時間（performance.now()）；0 表示還沒有輸入 */
	let lastChangeAt = 0;

	const segments = computed(() => {
		const out: string[] = [];
		let start = 0;
		const cuts = [...boundaries.value.filter(b => b < text.value.length), text.value.length];
		for(const end of cuts) {
			const piece = text.value.slice(start, end);
			start = end;
			out.push(...piece.split(SEPARATORS).map(s => s.trim()).filter(Boolean));
		}
		return out;
	});

	function debug(line: string): void {
		if(!DEBUG) return;
		log.value = [...log.value.slice(-19), line];
	}

	/**
	 * 輸入框的內容變了（包含組字中）。文字變長時，若距離上一次變長已超過 GAP_MS，
	 * 就在這次輸入之前（上一次的結尾）切一段；確定的刪除讓文字變短時，拿掉超出範圍的分段點。
	 */
	function update(composing: boolean): void {
		const value = textEl.value?.value ?? text.value;
		if(value === text.value) return;
		text.value = value;
		const len = value.length;
		const now = performance.now();
		if(len > lastLen) {
			const gap = lastChangeAt ? now - lastChangeAt : 0;
			if(lastLen > 0 && gap > GAP_MS && !boundaries.value.includes(lastLen)) {
				boundaries.value = [...boundaries.value, lastLen];
			}
		} else if(len < lastLen && !composing) {
			boundaries.value = boundaries.value.filter(b => b < len);
		}
		// 間隔從上一次「有任何變動」算起：輸入法修正用字（變短、換字）緊接著的變長不是新的一段
		lastChangeAt = now;
		lastLen = len;
	}

	/** 距離上一次內容變動多久（ms，除錯紀錄用） */
	function sinceLast(): string {
		return lastChangeAt ? `+${Math.round(performance.now() - lastChangeAt)}ms` : "first";
	}

	function onInput(e: Event): void {
		const ie = e as InputEvent;
		const len = textEl.value?.value.length ?? 0;
		const data = JSON.stringify(ie.data);
		debug(`${sinceLast()} input ${ie.inputType} composing=${ie.isComposing} len=${len} ${data}`);
		update(ie.isComposing);
	}

	function onCompositionEnd(e: CompositionEvent): void {
		const len = textEl.value?.value.length ?? 0;
		debug(`${sinceLast()} compositionend len=${len} ${JSON.stringify(e.data)}`);
		update(false);
	}

	/**
	 * 打開輸入框並聚焦。要在按鈕的 click 裡**同步**呼叫：
	 * iOS 只有在使用者手勢中聚焦，才會叫出鍵盤，所以這裡直接改 DOM，不等 Vue 重新繪製。
	 */
	function show(): void {
		text.value = "";
		boundaries.value = [];
		log.value = [];
		lastLen = 0;
		lastChangeAt = 0;
		open.value = true;
		overlayEl.value?.classList.add("open");
		textEl.value?.focus();
	}

	function close(): void {
		open.value = false;
		textEl.value?.blur();
	}

	function apply(): void {
		emit("apply", segments.value.slice(0, MAX_OPTIONS));
		close();
	}

	defineExpose({ show });
</script>

<style scoped>
	.bulk-overlay {
		position: fixed;
		inset: 0;
		z-index: 1050;
		background: rgba(0, 0, 0, 0.5);
		display: none;
		align-items: flex-start;
		justify-content: center;
		padding: calc(1rem + env(safe-area-inset-top)) 1rem 1rem;
	}

	.bulk-overlay.open {
		display: flex;
	}

	.bulk-box {
		width: 100%;
		max-width: 32rem;
	}

	.bulk-text {
		/* 16px 以上，iOS 聚焦時才不會自動放大畫面 */
		font-size: 1.15rem;
	}

	.debug {
		max-height: 10rem;
		overflow-y: auto;
		white-space: pre-wrap;
		background: var(--bs-tertiary-bg);
		padding: 0.25rem 0.5rem;
	}
</style>
