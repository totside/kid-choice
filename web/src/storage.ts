/**
 * 常用選項與歷史紀錄的儲存層（對應 Android 版的 OptionRepository.kt），存在 localStorage。
 *
 * 兩者都是「成組」的：每一筆都是一整組選項（例如 ["蘋果","香蕉"]）。
 * - 常用選項：使用者收藏的選項組，整組去重，不限數量。
 * - 歷史紀錄：最近使用過的選項組，最多保留 MAX_HISTORY 組，最新在最前。
 *
 * localStorage 由同一個 origin 底下所有專案共用（GitHub Pages、tunnel-gateway），key 一律加專案前綴。
 * 讀寫失敗（無痕模式、儲存空間被清除）時當成空的，App 照常使用，只是不會記住。
 */
import { reactive } from "vue";

const PREFIX = "kid-choice:";
const KEY_FAVORITES = `${PREFIX}favorites`;
const KEY_HISTORY = `${PREFIX}history`;
const KEY_SHUFFLE = `${PREFIX}shuffle-enabled`;
// v2：與 Android 版相同，結束手勢說明是「向左滑」的版本
const KEY_CHOICE_HINT_DISMISSED = `${PREFIX}choice-hint-dismissed-v2`;

export const MAX_HISTORY = 10;

function read(key: string): string | null {
	try {
		return localStorage.getItem(key);
	} catch {
		return null;
	}
}

function write(key: string, value: string): void {
	try {
		localStorage.setItem(key, value);
	} catch {
		// 存不了就算了（下次開啟不會記得）
	}
}

function readGroups(key: string): string[][] {
	try {
		const raw: unknown = JSON.parse(read(key) ?? "[]");
		if(!Array.isArray(raw)) return [];
		return raw
			.filter((g): g is unknown[] => Array.isArray(g))
			.map(g => g.filter((s): s is string => typeof s === "string"));
	} catch {
		return [];
	}
}

function sameGroup(a: string[], b: string[]): boolean {
	return a.length === b.length && a.every((s, i) => s === b[i]);
}

function clean(group: string[]): string[] {
	return group.map(s => s.trim()).filter(Boolean);
}

export const store = reactive({
	favorites: readGroups(KEY_FAVORITES),
	history: readGroups(KEY_HISTORY),
	/** 進入選擇畫面時是否隨機排列選項（預設啟用） */
	shuffleEnabled: read(KEY_SHUFFLE) !== "false",
	/** 「向左滑結束」的操作提示是否已永久關閉 */
	choiceHintDismissed: read(KEY_CHOICE_HINT_DISMISSED) === "true",
});

export function setShuffleEnabled(enabled: boolean): void {
	store.shuffleEnabled = enabled;
	write(KEY_SHUFFLE, String(enabled));
}

export function dismissChoiceHint(): void {
	store.choiceHintDismissed = true;
	write(KEY_CHOICE_HINT_DISMISSED, "true");
}

/** 把一組選項加入常用；內容完全相同的組已存在則不重複加入 */
export function addFavorite(group: string[]): void {
	const cleaned = clean(group);
	const exists = store.favorites.some(g => sameGroup(g, cleaned));
	if(!cleaned.length || exists) return;
	store.favorites.push(cleaned);
	write(KEY_FAVORITES, JSON.stringify(store.favorites));
}

export function removeFavorite(group: string[]): void {
	const i = store.favorites.findIndex(g => sameGroup(g, group));
	if(i < 0) return;
	store.favorites.splice(i, 1);
	write(KEY_FAVORITES, JSON.stringify(store.favorites));
}

/** 記錄一組已使用的選項：相同的組已存在則移到最前，最多保留 MAX_HISTORY 組 */
export function recordHistory(group: string[]): void {
	const cleaned = clean(group);
	if(!cleaned.length) return;
	const rest = store.history.filter(g => !sameGroup(g, cleaned));
	store.history = [cleaned, ...rest].slice(0, MAX_HISTORY);
	write(KEY_HISTORY, JSON.stringify(store.history));
}

export function clearHistory(): void {
	store.history = [];
	write(KEY_HISTORY, "[]");
}
