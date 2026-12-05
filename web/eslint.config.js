import { defineConfig } from "eslint/config";
import { createConfig } from "@mutsuntsai/eslint";

export default defineConfig([
	...createConfig({
		ignores: ["dist/**", "generated/**"],
		// 註解預設用中文（見全域 CLAUDE.md），要允許非 ASCII 的註解
		nonAsciiComments: true,
		import: {
			files: ["**/*.{ts,vue}", "eslint.config.js"],
			// tsconfig.json 所在的資料夾
			project: ["."],
		},
		globals: {
			esm: ["eslint.config.js", "rsbuild.config.ts", "scripts/**"],
			browser: ["src/**"],
		},
	}),
	{
		files: ["src/**/*.{ts,vue}", "rsbuild.config.ts"],
		rules: {
			// 大多是版面尺寸（從 Android 版的 dp／sp 換算）、時間與模型參數，命名成常數反而難讀
			"@typescript-eslint/no-magic-numbers": "off",
		},
	},
	{
		files: ["src/**/use*.ts"],
		rules: {
			// composable 本來就是把共用的狀態與動作包在同一個函式裡
			"max-lines-per-function": "off",
		},
	},
	{
		files: ["src/tts/tts.worker.ts", "src/tts/model.ts"],
		rules: {
			// 合成請求要依序處理、下載串流要依序讀取，本來就是循序的
			"no-await-in-loop": "off",
		},
	},
]);
