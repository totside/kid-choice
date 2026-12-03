<template>
	<!-- 搬到 body 底下：#app 是 position: fixed（自成一個疊層），Bootstrap 的背景板會蓋住留在 #app 裡的對話框 -->
	<Teleport to="body">
		<div ref="modalEl" class="modal fade" tabindex="-1">
			<div class="modal-dialog modal-dialog-centered">
				<form class="modal-content" @submit.prevent="ok">
					<div class="modal-header">
						<h5 class="modal-title">{{ req?.options.title ?? (req?.kind === "prompt" ? "輸入" : "確認") }}</h5>
						<button
							type="button"
							class="btn-close"
							aria-label="關閉"
							data-bs-dismiss="modal"
						/>
					</div>
					<div class="modal-body">
						<p class="message mb-0">{{ req?.message }}</p>
						<input
							v-if="req?.kind === 'prompt'"
							ref="inputEl"
							v-model="value"
							class="form-control mt-3"
						>
					</div>
					<div class="modal-footer">
						<button type="button" class="btn btn-secondary" data-bs-dismiss="modal">{{ req?.options.cancelText ?? "取消" }}</button>
						<button
							ref="okEl"
							type="submit"
							class="btn"
							:class="req?.options.danger ? 'btn-danger' : 'btn-primary'"
						>
							{{ req?.options.okText ?? "確定" }}
						</button>
					</div>
				</form>
			</div>
		</div>
	</Teleport>
</template>

<script setup lang="ts">
	import Modal from "bootstrap/js/dist/modal";
	import { onBeforeUnmount, onMounted, ref, useTemplateRef, watch } from "vue";

	import { currentDialog, next } from "../dialog";

	import type { DialogRequest } from "../dialog";

	const modalEl = useTemplateRef<HTMLDivElement>("modalEl");
	const inputEl = useTemplateRef<HTMLInputElement>("inputEl");
	const okEl = useTemplateRef<HTMLButtonElement>("okEl");

	const req = ref<DialogRequest | null>(null);
	const value = ref("");
	let result: boolean | string | null = null;
	let modal: Modal | null = null;

	function onShown(): void {
		if(req.value?.kind === "prompt") {
			inputEl.value?.focus();
			inputEl.value?.select();
		} else {
			okEl.value?.focus();
		}
	}

	function onHidden(): void {
		const r = req.value;
		req.value = null;
		r?.resolve(result);
		next();
	}

	function ok(): void {
		result = req.value?.kind === "prompt" ? value.value : true;
		modal?.hide();
	}

	watch(currentDialog, d => {
		if(!d) return;
		req.value = d;
		value.value = d.options.defaultValue ?? "";
		result = d.kind === "prompt" ? null : false;
		modal?.show();
	});

	onMounted(() => {
		modal = new Modal(modalEl.value!);
		modalEl.value!.addEventListener("shown.bs.modal", onShown);
		modalEl.value!.addEventListener("hidden.bs.modal", onHidden);
	});

	onBeforeUnmount(() => modal?.dispose());
</script>

<style scoped>
	.message {
		white-space: pre-line;
	}
</style>
