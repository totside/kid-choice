<template>
	<div
		ref="rootEl"
		class="choice"
		data-bs-theme="light"
		@pointerdown="onDown"
		@pointermove="onMove"
		@pointerup="onUp"
		@pointercancel="onCancel"
		@contextmenu.prevent
	>
		<template v-for="(option, i) in options" :key="i">
			<div v-if="i > 0" class="divider"/>
			<div class="block">
				<VerticalText :chars="option.chars"/>
			</div>
		</template>
		<div
			v-if="dot"
			:key="dot.key"
			ref="dotEl"
			class="dot"
			:style="{ left: `${dot.x}px`, top: `${dot.y}px` }"
		/>
		<!-- 直向時提示轉橫向（iPhone 不能鎖定方向）；向左滑結束照樣有效 -->
		<div v-if="portrait" class="rotate-hint">
			<i class="bi bi-phone-landscape"/>
			<p>請把手機轉成橫向</p>
		</div>
	</div>
</template>

<script setup lang="ts">
	import { nextTick, onBeforeUnmount, ref, useTemplateRef } from "vue";

	import { speak } from "../tts/engine";
	import VerticalText from "./VerticalText.vue";

	import type { ChoiceOption } from "../types";

	const props = defineProps<{ options: ChoiceOption[] }>();
	const emit = defineEmits<{
		finish: [];
		/** 點選了一個區塊（slot 從 0 起算），給匿名使用數據用 */
		tap: [slot: number];
	}>();
	/**
	 * 給小朋友看的全螢幕選擇畫面（對應 Android 版的 ChoiceScreen.kt）。
	 * - 各選項橫向等分，之間以垂直粗線分割；每個選項直書、字旁標注音
	 * - 點選某區塊：朗讀，並在點擊處浮現一個橘色圓點（直徑約 2cm），10 秒內慢慢淡出
	 * - 整個畫面向左滑過半個螢幕寬：結束並回到設定畫面
	 *
	 * 觸控判定與 Android 版相同：追蹤第一指從落下到放開的水平位移。
	 * 向左超過畫面寬度 × SWIPE_LEFT_THRESHOLD_FRACTION → 結束（不朗讀）；
	 * 位移小於 SWIPE_MIN_DISTANCE_PX（幾乎沒動）→ 單擊，依落點 x 朗讀；介於兩者之間 → 手滑，不做任何事。
	 */
	const SWIPE_LEFT_THRESHOLD_FRACTION = 0.5;
	const SWIPE_MIN_DISTANCE_PX = 24;
	const DOT_FADE_MS = 10000;

	const rootEl = useTemplateRef<HTMLDivElement>("rootEl");
	const dotEl = useTemplateRef<HTMLDivElement>("dotEl");
	const dot = ref<{ x: number, y: number, key: number } | null>(null);

	const portraitQuery = matchMedia("(orientation: portrait)");
	const portrait = ref(portraitQuery.matches);
	function onOrientation(): void {
		portrait.value = portraitQuery.matches;
	}
	portraitQuery.addEventListener("change", onOrientation);
	onBeforeUnmount(() => portraitQuery.removeEventListener("change", onOrientation));

	/** 正在追蹤的第一指 */
	let active: { id: number, startX: number, startY: number, lastX: number } | null = null;

	function onDown(e: PointerEvent): void {
		// 多指觸控時只看第一指
		if(active) return;
		active = { id: e.pointerId, startX: e.clientX, startY: e.clientY, lastX: e.clientX };
	}

	function onMove(e: PointerEvent): void {
		if(active?.id === e.pointerId) active.lastX = e.clientX;
	}

	function onCancel(e: PointerEvent): void {
		if(active?.id === e.pointerId) active = null;
	}

	function onUp(e: PointerEvent): void {
		if(active?.id !== e.pointerId) return;
		const { startX, startY } = active;
		const deltaX = e.clientX - startX;
		active = null;
		const width = rootEl.value?.clientWidth ?? window.innerWidth;

		if(deltaX <= -width * SWIPE_LEFT_THRESHOLD_FRACTION) {
			emit("finish");
			return;
		}
		if(Math.abs(deltaX) >= SWIPE_MIN_DISTANCE_PX || portrait.value) return;

		const count = props.options.length;
		if(!count || width <= 0) return;
		const rect = rootEl.value!.getBoundingClientRect();
		const slot = Math.min(count - 1, Math.max(0, Math.floor((startX - rect.left) / width * count)));
		showDot(startX - rect.left, startY - rect.top);
		emit("tap", slot);
		// 在 pointerup 裡直接呼叫：這是使用者手勢，iOS 才允許恢復 AudioContext
		speak(props.options[slot].text);
	}

	function showDot(x: number, y: number): void {
		dot.value = { x, y, key: (dot.value?.key ?? 0) + 1 };
		// 每次點擊重新開始一輪淡出（即使連點同一處）
		nextTick(() => {
			dotEl.value?.animate([{ opacity: 0.7 }, { opacity: 0 }], { duration: DOT_FADE_MS, fill: "forwards" });
		});
	}
</script>

<style scoped>
	.choice {
		position: fixed;
		inset: 0;
		display: flex;
		background: #fff;
		color: #212121;
		touch-action: none;
		user-select: none;
		-webkit-user-select: none;
		-webkit-touch-callout: none;
		overflow: hidden;
		/* 瀏海與圓角的安全範圍 */
		padding: env(safe-area-inset-top) env(safe-area-inset-right) env(safe-area-inset-bottom) env(safe-area-inset-left);
	}

	.block {
		flex: 1 1 0;
		min-width: 0;
		position: relative;
	}

	.divider {
		flex: 0 0 4px;
		background: #424242;
	}

	.dot {
		position: absolute;
		/* 實體約 1cm 半徑（CSS 的 cm 依 96dpi 換算，與實體長度不一定相同） */
		width: 2cm;
		height: 2cm;
		margin: -1cm 0 0 -1cm;
		border-radius: 50%;
		background: #ff7f11;
		opacity: 0;
		pointer-events: none;
	}

	.rotate-hint {
		position: absolute;
		inset: 0;
		display: flex;
		flex-direction: column;
		align-items: center;
		justify-content: center;
		background: rgba(255, 255, 255, 0.96);
		color: #424242;
		font-size: 1.4rem;
	}

	.rotate-hint .bi {
		font-size: 4rem;
		margin-bottom: 1rem;
	}
</style>
