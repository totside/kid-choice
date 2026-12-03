/**
 * 非同步對話框（取代原生 confirm／prompt）。App.vue 放唯一的 DialogHost 顯示，請求依序排隊。
 */
import { shallowRef } from "vue";

export interface DialogOptions {
	title?: string;
	okText?: string;
	cancelText?: string;
	/** 無法復原的動作：確定按鈕用紅色 */
	danger?: boolean;
	/** prompt 的預設值 */
	defaultValue?: string;
}

export interface DialogRequest {
	kind: "confirm" | "prompt";
	message: string;
	options: DialogOptions;
	resolve: (value: boolean | string | null) => void;
}

const queue: DialogRequest[] = [];
export const currentDialog = shallowRef<DialogRequest | null>(null);

function enqueue(req: DialogRequest): void {
	queue.push(req);
	if(!currentDialog.value) next();
}

/** DialogHost 在對話框完全關閉後呼叫，換下一個請求 */
export function next(): void {
	currentDialog.value = queue.shift() ?? null;
}

export function confirmDialog(
	message: string, options: DialogOptions = {}
): Promise<boolean> {
	return new Promise(resolve => {
		enqueue({ kind: "confirm", message, options, resolve: v => resolve(v === true) });
	});
}

export function promptDialog(
	message: string, options: DialogOptions = {}
): Promise<string | null> {
	return new Promise(resolve => {
		const done = (v: boolean | string | null): void => {
			resolve(typeof v === "string" ? v : null);
		};
		enqueue({ kind: "prompt", message, options, resolve: done });
	});
}
