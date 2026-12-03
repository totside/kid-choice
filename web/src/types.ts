/** 一個字與它的注音（非漢字的注音為空字串） */
export interface ZhuyinChar {
	char: string;
	zhuyin: string;
}

/** 進入選擇畫面的一個選項：朗讀用原文，顯示用逐字注音 */
export interface ChoiceOption {
	text: string;
	chars: ZhuyinChar[];
}

/** 選項數量上下限（手動輸入、套用常用／歷史、一口氣唸全部皆共用） */
export const MIN_OPTIONS = 2;
export const MAX_OPTIONS = 4;
