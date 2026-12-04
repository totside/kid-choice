/**
 * onnxruntime-web 檔案的目錄（相對於 base，例如 "ort-1.23.2/"），
 * 由 rsbuild.config.ts 的 source.define 注入
 */
declare const ORT_DIR: string;

/** 語音模型（model.onnx）的檔案大小（bytes），建置時由 rsbuild.config.ts 讀取後注入 */
declare const MODEL_BYTES: number;

declare module "*.vue" {
	import type { DefineComponent } from "vue";

	const component: DefineComponent;
	export default component;
}
