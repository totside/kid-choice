/** 簡單的提示訊息（對應 Android 版的 Toast），由 App.vue 顯示，幾秒後自動消失 */
import { ref } from "vue";

const DURATION_MS = 2500;

export const toastMessage = ref("");
let timer: ReturnType<typeof setTimeout> | null = null;

export function showToast(message: string, durationMs = DURATION_MS): void {
	toastMessage.value = message;
	if(timer) clearTimeout(timer);
	timer = setTimeout(() => {
		toastMessage.value = "";
		timer = null;
	}, durationMs);
}
