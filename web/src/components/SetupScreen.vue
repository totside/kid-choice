<template>
	<div class="setup d-flex flex-column">
		<!-- 新版的 Service Worker 已經接手：重新載入才會用新版（不自動重新載入，免得打斷正在輸入的家長） -->
		<button
			v-if="updateReady"
			type="button"
			class="btn btn-primary rounded-0 flex-shrink-0 update-bar"
			@click="reload"
		>
			<i class="bi bi-arrow-clockwise me-1"/>有新版本了，點這裡更新
		</button>
		<ul class="nav nav-tabs nav-fill flex-shrink-0 pt-1" role="tablist">
			<li
				v-for="(title, i) in TABS"
				:key="title"
				class="nav-item"
				role="presentation"
			>
				<button
					type="button"
					class="nav-link"
					:class="{ active: tab === i }"
					role="tab"
					:aria-selected="tab === i"
					@click="tab = i"
				>
					{{ title }}
				</button>
			</li>
		</ul>

		<!-- 分頁一：手動輸入 -->
		<div v-if="tab === 0" class="tab-body manual d-flex flex-column align-items-center">
			<!-- 一口氣唸全部只開放 iPhone／iPad（見 BulkInput.vue 的說明） -->
			<div v-if="BULK_INPUT" class="d-flex align-items-center gap-1 mb-2">
				<button type="button" class="btn btn-primary" @click="bulkInput?.show()">
					<i class="bi bi-mic-fill me-2"/>一口氣唸全部
				</button>
				<button
					type="button"
					class="btn btn-link btn-icon text-body-secondary"
					aria-label="說明"
					@click="showBulkHint = !showBulkHint"
				>
					<i class="bi bi-question-circle fs-5"/>
				</button>
			</div>
			<p v-if="BULK_INPUT && showBulkHint" class="small text-body-secondary mb-2 text-center">
				用鍵盤的語音輸入一次說完所有選項，每個選項之間停一下就會自動分開。<br>
				每一格也可以點進去後，用鍵盤的語音輸入單獨填寫。
			</p>

			<div class="w-100 option-list">
				<div v-for="(value, i) in options" :key="i" class="d-flex align-items-center my-2">
					<div class="form-floating flex-grow-1 position-relative">
						<input
							:id="`option-${i}`"
							:ref="el => setInputRef(el, i)"
							:value="value"
							class="form-control option-input"
							:placeholder="`輸入第 ${i + 1} 個選項`"
							:enterkeyhint="i === options.length - 1 ? 'done' : 'next'"
							autocomplete="off"
							@input="setOption(i, ($event.target as HTMLInputElement).value)"
							@keydown.enter.prevent="onEnter(i)"
						>
						<label :for="`option-${i}`">輸入第 {{ i + 1 }} 個選項</label>
						<!-- 超過 2 個：移除整列；剛好 2 個但有文字：清空這一格；剛好 2 個且是空的：不顯示 -->
						<button
							v-if="options.length > MIN_OPTIONS || value"
							type="button"
							class="btn btn-link btn-icon text-body-secondary clear-btn"
							:aria-label="options.length > MIN_OPTIONS ? '移除' : '清除文字'"
							@click="removeOrClear(i)"
						>
							<i class="bi bi-x-lg"/>
						</button>
					</div>
				</div>
			</div>

			<button
				v-if="options.length < MAX_OPTIONS"
				type="button"
				class="btn btn-outline-primary mt-2"
				@click="addOption"
			>
				<i class="bi bi-plus-lg me-1"/>新增選項
			</button>

			<div class="flex-grow-1" style="min-height: 20px;"/>

			<div class="d-flex flex-wrap justify-content-center column-gap-4">
				<div class="form-check my-1">
					<input
						id="shuffle"
						class="form-check-input"
						type="checkbox"
						:checked="store.shuffleEnabled"
						@change="setShuffleEnabled(($event.target as HTMLInputElement).checked)"
					>
					<label class="form-check-label" for="shuffle">隨機排列</label>
				</div>
				<div class="form-check my-1">
					<input
						id="add-favorite"
						v-model="addToFavorites"
						class="form-check-input"
						type="checkbox"
					>
					<label class="form-check-label" for="add-favorite">加入常用選項</label>
				</div>
			</div>

			<button
				type="button"
				class="btn btn-primary btn-lg start-btn mt-3"
				:disabled="engine.status !== 'ready'"
				@click="submit"
			>
				{{ startLabel }}
			</button>
			<!-- 下載模型時的說明：很多人等不到載入完成就離開（2026-12-05 GA：一半的訪客） -->
			<p v-if="downloading" class="small text-body-secondary mt-2 mb-0 text-center">
				（只需下載一次）
			</p>
			<p v-if="engine.mode === 'system'" class="small text-body-secondary mt-2 mb-0 text-center">
				這個瀏覽器版本較舊，改用裝置內建的語音朗讀，讀音可能跟注音不一樣。
				iPhone／iPad 更新到 iOS 18 以上就會使用台灣腔語音。
			</p>
			<p v-if="engine.status === 'error'" class="small text-danger mt-2 mb-0 text-break error-detail">
				{{ engine.error }}
			</p>
		</div>

		<GroupList v-else-if="tab === 1" kind="favorites" @apply="g => apply(g, 'favorites')"/>
		<GroupList v-else kind="history" @apply="g => apply(g, 'history')"/>
		<BulkInput v-if="BULK_INPUT" ref="bulkInput" @apply="applyBulk"/>
	</div>
</template>

<script setup lang="ts">
	import { computed, nextTick, ref, useTemplateRef } from "vue";

	import { updateReady } from "../coi";
	import { isIOS } from "../platform";
	import { addFavorite, setShuffleEnabled, store } from "../storage";
	import { showToast } from "../toast";
	import { engine } from "../tts/engine";
	import { MAX_OPTIONS, MIN_OPTIONS } from "../types";
	import BulkInput from "./BulkInput.vue";
	import GroupList from "./GroupList.vue";

	import type { ComponentPublicInstance } from "vue";
	import type { OptionSource } from "../analytics";

	const options = defineModel<string[]>("options", { required: true });

	const emit = defineEmits<{
		start: [confirmed: string[]];
		/** 整組填入選項（給匿名使用數據：來源、是否用一口氣唸全部） */
		fill: [source: OptionSource, bulk: boolean];
	}>();

	const TABS = ["手動輸入", "常用選項", "歷史紀錄"];
	/** 是否提供「一口氣唸全部」：只開放 iPhone／iPad（2026-12-03 使用者決定） */
	const BULK_INPUT = isIOS();

	const tab = ref(0);
	const showBulkHint = ref(false);
	/** 「送出時把這組加入常用」的一次性勾選（不記住，送出後自動取消） */
	const addToFavorites = ref(false);
	const inputs: (HTMLInputElement | null)[] = [];
	const bulkInput = useTemplateRef<InstanceType<typeof BulkInput>>("bulkInput");

	/** 正在下載語音模型（有進度可以顯示） */
	const downloading = computed(() => engine.status === "loading" && engine.total > 0);

	const startLabel = computed(() => {
		if(engine.status === "ready") return "開始選擇";
		if(engine.status === "error") return "語音引擎啟動失敗";
		if(engine.total > 0) {
			const percent = Math.floor(engine.loaded / engine.total * 100);
			return `下載語音模型 ${percent}%`;
		}
		return "語音引擎啟動中…";
	});

	function setInputRef(el: Element | ComponentPublicInstance | null, i: number): void {
		inputs[i] = el as HTMLInputElement | null;
	}

	function setOption(i: number, value: string): void {
		const next = [...options.value];
		next[i] = value;
		options.value = next;
	}

	function addOption(): void {
		options.value = [...options.value, ""];
		nextTick(() => inputs[options.value.length - 1]?.focus());
	}

	function removeOrClear(i: number): void {
		if(options.value.length > MIN_OPTIONS) options.value = options.value.filter((_, j) => j !== i);
		else setOption(i, "");
	}

	/** Enter：不是最後一格就跳下一格，最後一格等同按「開始選擇」 */
	function onEnter(i: number): void {
		if(i < options.value.length - 1) inputs[i + 1]?.focus();
		else submit();
	}

	/** 送出：去空白、去空項、檢查數量；勾了「加入常用」就先收藏；啟用隨機排列就先洗牌 */
	function submit(): void {
		if(engine.status !== "ready") return;
		const confirmed = options.value.map(s => s.trim()).filter(Boolean);
		if(confirmed.length < MIN_OPTIONS) {
			showToast("至少要填寫兩個選項喔");
			return;
		}
		if(addToFavorites.value) {
			addFavorite(confirmed);
			addToFavorites.value = false;
		}
		(document.activeElement as HTMLElement | null)?.blur();
		emit("start", store.shuffleEnabled ? shuffled(confirmed) : confirmed);
	}

	function shuffled<T>(arr: T[]): T[] {
		const a = [...arr];
		for(let i = a.length - 1; i > 0; i--) {
			const j = Math.floor(Math.random() * (i + 1));
			[a[i], a[j]] = [a[j], a[i]];
		}
		return a;
	}

	/** 點選常用／歷史的一組：整組取代手動輸入的內容，切回手動輸入分頁 */
	function apply(group: string[], source: OptionSource): void {
		options.value = [...group];
		tab.value = 0;
		emit("fill", source, false);
	}

	function reload(): void {
		location.reload();
	}

	/** 一口氣唸全部：整組取代手動輸入內容（BulkInput 已取前 4 段；不足 2 段時補空格） */
	function applyBulk(segments: string[]): void {
		const next = segments.slice(0, MAX_OPTIONS);
		while(next.length < MIN_OPTIONS) next.push("");
		options.value = next;
		// 整組換成唸的內容，來源回到手動輸入（與 Android 版相同）
		emit("fill", "manual", true);
	}
</script>

<style scoped>
	.setup {
		height: 100%;
		max-width: 40rem;
		margin: 0 auto;
	}

	.tab-body {
		flex: 1 1 auto;
		overflow-y: auto;
		padding: 1rem 1rem calc(1rem + env(safe-area-inset-bottom));
	}

	.manual {
		padding-left: 1.25rem;
		padding-right: 1.25rem;
	}

	.option-input {
		font-size: 1.15rem;
		padding-right: 3rem;
	}

	.clear-btn {
		position: absolute;
		top: 50%;
		right: 0.25rem;
		transform: translateY(-50%);
		z-index: 5;
	}

	.start-btn {
		font-size: 1.25rem;
		padding-left: 2.5rem;
		padding-right: 2.5rem;
		min-width: 14rem;
	}

	.error-detail {
		white-space: pre-line;
		max-height: 8rem;
		overflow-y: auto;
	}

</style>
