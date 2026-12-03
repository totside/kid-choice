<template>
	<div class="ruby" :style="vars">
		<div class="big">{{ char }}</div>
		<!-- 注音欄：固定寬度，沒有注音的字（英數）也保留同寬的空白，大字才會對齊同一條中線 -->
		<div class="zy-col">
			<div v-if="symbols" class="zy-inner">
				<div class="symbols">
					<span v-for="(s, i) in symbols" :key="i" class="sym">{{ s }}</span>
				</div>
				<span v-if="tone === '˙'" class="light">˙</span>
				<span v-else-if="tone" class="tone">{{ tone }}</span>
			</div>
		</div>
	</div>
</template>

<script setup lang="ts">
	import { computed } from "vue";

	/**
	 * 一個「大字＋右側直排注音」的單位，排版規則移植自 Android 版 ChoiceScreen.kt 的 RubyChar
	 * （CLAUDE.md「直書注音排版的關鍵知識」）：
	 *
	 * - 大字佔的版面高度（字間距）＝字級；字本身可以溢出版面盒而不被裁切。
	 * - 注音字級為大字的 32%；注音欄寬＝左間距 0.5 ＋符號寬約 1（× 注音字級）。
	 * - 符號串在注音欄內置中、SpaceEvenly 分布；三個符號的欄高收緊成 0.82 倍。
	 * - 聲調以注音欄的右緣中線為基準，往下偏移 colHeight × (n−1)/(2n) 對齊最後一個符號，
	 *   再依聲調微調（四聲略上 0.15、二聲 0.45、三聲 0.30，× 注音字級），往右 0.55。
	 * - 輕聲放在第一個符號正上方：往上偏移 colHeight × (n−1)/(2n) 再上挪 0.30。
	 */
	const props = defineProps<{ char: string, zhuyin: string, size: number }>();

	const TONE_MARKS = new Set(["ˊ", "ˇ", "ˋ", "˙"]);
	const TONE_ADJUST: Record<string, number> = { ˋ: -0.15, ˊ: -0.45, ˇ: -0.30 };

	const tone = computed(() => {
		const last = props.zhuyin.at(-1);
		return last && TONE_MARKS.has(last) ? last : "";
	});
	const symbols = computed(() => (tone.value ? props.zhuyin.slice(0, -1) : props.zhuyin));

	const vars = computed(() => {
		const f = props.size;
		const z = f * 0.32;
		const n = symbols.value.length;
		const colHeight = n >= 3 ? f * 0.82 : f;
		const edge = n > 0 ? colHeight * (n - 1) / (2 * n) : 0;
		const toneY = edge + (TONE_ADJUST[tone.value] ?? 0) * z;
		const lightY = -edge - z * 0.30;
		return {
			"--f": `${f}px`,
			"--z": `${z}px`,
			"--col-h": `${colHeight}px`,
			"--tone-x": `${z * 0.55}px`,
			"--tone-y": `${toneY}px`,
			"--light-y": `${lightY}px`,
		};
	});
</script>

<style scoped>
	.ruby {
		display: flex;
		align-items: flex-start;
		height: var(--f);
	}

	.big {
		height: var(--f);
		display: flex;
		align-items: center;
		justify-content: center;
		font-size: var(--f);
		line-height: 1;
		color: #212121;
	}

	.zy-col {
		height: var(--f);
		width: calc(var(--z) * 1.5);
		padding-left: calc(var(--z) * 0.5);
		box-sizing: border-box;
		flex-shrink: 0;
	}

	.zy-inner {
		position: relative;
		width: 100%;
		height: 100%;
		display: flex;
		align-items: center;
		justify-content: center;
		color: #424242;
		font-size: var(--z);
		font-weight: bold;
		line-height: 1;
	}

	.symbols {
		height: var(--col-h);
		display: flex;
		flex-direction: column;
		align-items: center;
		justify-content: space-evenly;
	}

	.sym {
		height: calc(var(--z) * 0.66);
		display: flex;
		align-items: center;
	}

	.light {
		position: absolute;
		left: 50%;
		top: 50%;
		transform: translate(-50%, calc(-50% + var(--light-y)));
	}

	.tone {
		position: absolute;
		right: 0;
		top: 50%;
		transform: translate(var(--tone-x), calc(-50% + var(--tone-y)));
	}
</style>
