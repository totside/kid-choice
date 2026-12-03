<template>
	<!--
		搬到 body 底下：#app 是 position: fixed（自成一個疊層），留在 #app 裡的話，
		Bootstrap 加在 body 的背景板會整個蓋在對話框上面（2026-12-03 使用者回報）
	-->
	<Teleport to="body">
		<div
			ref="modalEl"
			class="modal fade"
			tabindex="-1"
			data-bs-backdrop="static"
			data-bs-keyboard="false"
		>
			<div class="modal-dialog modal-dialog-centered">
				<div class="modal-content">
					<div class="modal-header">
						<h5 class="modal-title">操作說明</h5>
					</div>
					<div class="modal-body">
						<p>進入選擇畫面後，小朋友點選項就會朗讀。</p>
						<p>大人若要重新出題，用一根手指在畫面上<strong>向左滑過半個螢幕</strong>，就可以回到這裡。</p>
						<p v-if="isIos" class="small text-body-secondary">
							iPhone 建議先用 Safari 的「分享 → 加入主畫面」，從主畫面開啟才能全螢幕顯示。
						</p>
						<div class="form-check mt-3 mb-0">
							<input
								id="hint-dont-show"
								v-model="dontShowAgain"
								class="form-check-input"
								type="checkbox"
							>
							<label class="form-check-label" for="hint-dont-show">我知道了，不要再顯示</label>
						</div>
					</div>
					<div class="modal-footer">
						<button type="button" class="btn btn-primary" @click="onContinue">繼續</button>
					</div>
				</div>
			</div>
		</div>
	</Teleport>
</template>

<script setup lang="ts">
	import Modal from "bootstrap/js/dist/modal";
	import { onBeforeUnmount, onMounted, ref, useTemplateRef, watch } from "vue";

	import { isIOS } from "../platform";

	/**
	 * 首次進入選擇畫面前的操作提示（對應 Android 版的 ChoiceHintDialog）。
	 * 刻意不能用點背景或 Esc 關閉：必須按「繼續」才能進入，確保提示至少被看過一次。
	 */
	const props = defineProps<{ open: boolean }>();
	const emit = defineEmits<{ continue: [dontShowAgain: boolean] }>();

	const modalEl = useTemplateRef<HTMLDivElement>("modalEl");
	const dontShowAgain = ref(false);
	let modal: Modal | null = null;

	/** iPhone／iPad 而且還沒加入主畫面（沒有 Fullscreen API，只能靠 standalone 模式全螢幕） */
	const isIos = isIOS() && !matchMedia("(display-mode: standalone)").matches;

	function onContinue(): void {
		// 在 click 裡直接通知（進入選擇畫面要在使用者手勢裡解鎖音訊與全螢幕），不等關閉動畫
		emit("continue", dontShowAgain.value);
		modal?.hide();
	}

	watch(() => props.open, open => {
		if(open) {
			dontShowAgain.value = false;
			modal?.show();
		} else {
			modal?.hide();
		}
	});

	onMounted(() => {
		modal = new Modal(modalEl.value!);
	});
	onBeforeUnmount(() => modal?.dispose());
</script>
