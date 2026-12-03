<template>
	<div class="tab-body">
		<p v-if="!groups.length" class="empty text-body-secondary">
			<template v-if="kind === 'favorites'">
				還沒有常用選項。<br>
				在「手動輸入」填好選項後，勾選「加入常用選項」並開始選擇即可收藏。
			</template>
			<template v-else>
				還沒有歷史紀錄。<br>
				按下「開始選擇」後，使用過的選項會記錄在這裡。
			</template>
		</p>
		<div v-for="(group, i) in groups" :key="i" class="card mb-2">
			<div class="d-flex align-items-center">
				<button type="button" class="group-btn flex-grow-1 text-start" @click="emit('apply', group)">
					{{ group.join("、") }}
				</button>
				<button
					v-if="kind === 'favorites'"
					type="button"
					class="btn btn-link btn-icon text-body-secondary me-1"
					aria-label="刪除"
					@click="deleteFavorite(group)"
				>
					<i class="bi bi-trash fs-5"/>
				</button>
			</div>
		</div>
		<div v-if="kind === 'history' && groups.length" class="text-center mt-3">
			<button type="button" class="btn btn-outline-secondary" @click="clearAllHistory">
				<i class="bi bi-trash me-1"/>清除歷史紀錄
			</button>
		</div>
	</div>
</template>

<script setup lang="ts">
	import { computed } from "vue";

	import { confirmDialog } from "../dialog";
	import { clearHistory, removeFavorite, store } from "../storage";

	/**
	 * 設定畫面的「常用選項」與「歷史紀錄」分頁：點選整組套用；
	 * 常用選項可以逐組刪除，歷史紀錄可以全部清除（都要確認）。
	 */
	const props = defineProps<{ kind: "favorites" | "history" }>();
	const emit = defineEmits<{ apply: [group: string[]] }>();

	const groups = computed(() => (props.kind === "favorites" ? store.favorites : store.history));

	async function deleteFavorite(group: string[]): Promise<void> {
		const message = `確定要刪除這組常用選項嗎？\n\n${group.join("、")}`;
		const ok = await confirmDialog(message, {
			title: "刪除常用選項", okText: "刪除", danger: true,
		});
		if(ok) removeFavorite(group);
	}

	async function clearAllHistory(): Promise<void> {
		const message = "確定要清除全部的歷史紀錄嗎？此動作無法復原。";
		const ok = await confirmDialog(message, {
			title: "清除歷史紀錄", okText: "清除", danger: true,
		});
		if(ok) clearHistory();
	}
</script>

<style scoped>
	.tab-body {
		flex: 1 1 auto;
		overflow-y: auto;
		padding: 1rem 1rem calc(1rem + env(safe-area-inset-bottom));
	}

	.empty {
		margin-top: 3rem;
		text-align: center;
	}

	.group-btn {
		background: none;
		border: 0;
		color: inherit;
		font-size: 1.15rem;
		font-weight: 500;
		padding: 0.9rem 1rem;
		width: 100%;
	}
</style>
