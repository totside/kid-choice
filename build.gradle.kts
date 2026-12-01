// 頂層建置檔，宣告所有子模組共用的 plugin 版本
plugins {
	id("com.android.application") version "9.4.1" apply false
	id("org.jetbrains.kotlin.plugin.compose") version "2.2.10" apply false
	// Firebase 設定檔處理（與 kid-puzzle 同版本）；app 模組只在有 google-services.json 時才套用
	id("com.google.gms.google-services") version "4.4.4" apply false
}
