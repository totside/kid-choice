<template>
	<div ref="boxEl" class="vt-box">
		<div class="vt" :style="{ '--f': `${fontSize}px` }">
			<template v-for="(unit, i) in units" :key="i">
				<div v-if="unit.kind === 'number'" class="number" :style="{ fontSize: `${fontSize * numberScale(unit.digits)}px` }">
					{{ unit.digits }}
				</div>
				<RubyChar
					v-else
					:char="unit.char"
					:zhuyin="unit.zhuyin"
					:size="fontSize"
				/>
			</template>
		</div>
	</div>
</template>

<script setup lang="ts">
	import { computed, onBeforeUnmount, onMounted, ref, useTemplateRef } from "vue";

	import RubyChar from "./RubyChar.vue";

	import type { ZhuyinChar } from "../types";

	/**
	 * 直書文字：逐字由上而下排列，每個字右側標注音（對應 Android 版 ChoiceScreen.kt 的 VerticalText）。
	 * 連續的阿拉伯數字併成一組橫排、共佔一個字位（「20」不會上下拆成「2」「0」）。
	 *
	 * 字級依字數決定（與 Android 版相同：≤2 字 92、≤4 字 70、≤6 字 54、其餘 42），
	 * 放不下時再依區塊的高度與寬度縮小。Android 版是改成可捲動，但網頁的選擇畫面整個關掉了捲動
	 * （觸控全部交給點選／滑動判定），所以改成縮小字級。
	 */
	type Unit = { kind: "char", char: string, zhuyin: string } | { kind: "number", digits: string };

	const props = defineProps<{ chars: ZhuyinChar[] }>();

	/** 一個字位的寬度（大字＋注音欄）相對於字級的倍數：1 ＋ 注音欄 0.32 × 1.5 */
	const UNIT_WIDTH = 1 + 0.32 * 1.5;
	/** 區塊左右、上下的留白（px），同 Android 版的 padding(horizontal = 12.dp, vertical = 4.dp) */
	const PAD_X = 12;
	const PAD_Y = 4;

	const boxEl = useTemplateRef<HTMLDivElement>("boxEl");
	const boxW = ref(0);
	const boxH = ref(0);

	function isPlainDigit(c: ZhuyinChar): boolean {
		return c.char.length === 1 && c.char >= "0" && c.char <= "9" && !c.zhuyin;
	}

	const units = computed<Unit[]>(() => {
		const out: Unit[] = [];
		const chars = props.chars;
		let i = 0;
		while(i < chars.length) {
			if(isPlainDigit(chars[i])) {
				let digits = "";
				while(i < chars.length && isPlainDigit(chars[i])) digits += chars[i++].char;
				out.push({ kind: "number", digits });
			} else {
				out.push({ kind: "char", ...chars[i++] });
			}
		}
		return out;
	});

	const fontSize = computed(() => {
		const n = props.chars.length;
		let size = baseSize(n);
		const count = Math.max(1, units.value.length);
		if(boxH.value > 0) size = Math.min(size, (boxH.value - PAD_Y * 2) / count);
		if(boxW.value > 0) size = Math.min(size, (boxW.value - PAD_X * 2) / UNIT_WIDTH);
		return Math.max(12, Math.floor(size));
	});

	/** 數字位數多時等比縮小，整組寬度大致不超過約兩個字寬 */
	function numberScale(digits: string): number {
		const len = digits.length;
		if(len <= 2) return 1;
		if(len === 3) return 0.72;
		if(len === 4) return 0.56;
		return 0.46;
	}

	/** 依字數決定的字級（字少時更大更醒目） */
	function baseSize(n: number): number {
		if(n <= 2) return 92;
		if(n <= 4) return 70;
		if(n <= 6) return 54;
		return 42;
	}

	let observer: ResizeObserver | null = null;
	onMounted(() => {
		observer = new ResizeObserver(([entry]) => {
			boxW.value = entry.contentRect.width;
			boxH.value = entry.contentRect.height;
		});
		observer.observe(boxEl.value!);
	});
	onBeforeUnmount(() => observer?.disconnect());
</script>

<style scoped>
	.vt-box {
		position: absolute;
		inset: 0;
		display: flex;
		align-items: center;
		justify-content: center;
		overflow: hidden;
	}

	.vt {
		display: flex;
		flex-direction: column;
		align-items: center;
		font-family: "KidChoice Kai", serif;
	}

	.number {
		/* 與 RubyChar 一致的字位高度 */
		height: var(--f);
		display: flex;
		align-items: center;
		justify-content: center;
		line-height: 1;
		white-space: nowrap;
		color: #212121;
	}
</style>
