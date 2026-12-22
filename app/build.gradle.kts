import java.io.FileInputStream
import java.util.Properties

plugins {
	id("com.android.application")
	id("org.jetbrains.kotlin.plugin.compose")
}

// 匿名使用數據（Firebase Analytics，見 README「隱私」與 analytics/Analytics.kt）：
// 只有 app/google-services.json 存在時才套用 google-services plugin。
// 沒有這個檔案時照樣能建置與執行，只是 FirebaseApp 不會初始化、不送任何數據。
if (file("google-services.json").exists()) {
	apply(plugin = "com.google.gms.google-services")
} else {
	logger.warn("找不到 app/google-services.json：這次建置不含 Firebase 設定，App 不會送出使用數據。")
}

// 發布簽章（2026-12-01，與 kid-puzzle 共用 TotSide 的金鑰）：
// 先讀專案根目錄的 key.properties（不進 git），沒有的話改讀環境變數（給 CI 用）。
// key.properties 的內容：storeFile（金鑰的絕對路徑）、storePassword、keyAlias、keyPassword。
// 兩者都沒有時 release 不簽章（產生 app-release-unsigned.apk，無法安裝），
// 刻意不退回 debug 金鑰，避免不小心發布了 debug 簽章的 APK。
val keystoreProperties = Properties().apply {
	val f = rootProject.file("key.properties")
	if (f.exists()) FileInputStream(f).use { load(it) }
}

fun keystoreValue(key: String, env: String): String? = keystoreProperties.getProperty(key) ?: System.getenv(env)

val signingStoreFile = keystoreValue("storeFile", "ANDROID_KEYSTORE_PATH")
val signingStorePassword = keystoreValue("storePassword", "ANDROID_KEYSTORE_PASSWORD")
val signingKeyAlias = keystoreValue("keyAlias", "ANDROID_KEY_ALIAS")
val signingKeyPassword = keystoreValue("keyPassword", "ANDROID_KEY_PASSWORD")
val hasReleaseSigning = listOf(signingStoreFile, signingStorePassword, signingKeyAlias, signingKeyPassword).all { it != null }

android {
	namespace = "com.abstreamace.kidchoice"
	compileSdk = 37

	defaultConfig {
		applicationId = "com.abstreamace.kidchoice"
		minSdk = 24
		targetSdk = 37
		// 每次發布都要遞增 versionCode（否則已安裝的使用者無法更新）；發布流程見 tools/release.ps1
		versionCode = 9
		versionName = "1.0.8"

		ndk {
			// fork 的 sherpa .so 目前只 build 了 arm64-v8a。
			// 限定只打包 arm64，避免在其他 ABI（如模擬器 x86_64）安裝後因缺 .so 而崩。
			// 因此刻意不支援 x86_64（ChromeOS），壓掉對應的 lint 警告。
			//noinspection ChromeOsAbiSupport
			abiFilters += "arm64-v8a"
		}
	}

	signingConfigs {
		if (hasReleaseSigning) {
			create("release") {
				storeFile = file(signingStoreFile!!)
				storePassword = signingStorePassword
				keyAlias = signingKeyAlias
				keyPassword = signingKeyPassword
			}
		}
	}

	buildTypes {
		// debug 版用不同的 applicationId 與桌面名稱（src/debug/res/values/strings.xml），可以和正式版並存安裝。
		// google-services.json 只登記了正式版的 ID，debug 版不處理 Firebase 設定（見下方 tasks），不送使用數據。
		debug {
			applicationIdSuffix = ".dev"
		}
		release {
			if (hasReleaseSigning) signingConfig = signingConfigs.getByName("release")
			isMinifyEnabled = false
			proguardFiles(
				getDefaultProguardFile("proguard-android-optimize.txt"),
				"proguard-rules.pro"
			)
		}
	}

	androidResources {
		// 內嵌的 .onnx 模型不壓縮：sherpa-onnx 需要從檔案 mmap，且壓縮對已壓縮的權重無益。
		noCompress += "onnx"
	}

	compileOptions {
		sourceCompatibility = JavaVersion.VERSION_17
		targetCompatibility = JavaVersion.VERSION_17
	}

	buildFeatures {
		compose = true
	}
}

// 測試更新流程用：`gradlew assembleDebug -PtestVersionName=1.0.0` 讓 debug 版假裝是舊版，啟動時就會查到新版。
// 只影響 debug；release 一律用 defaultConfig 的 versionName（tools/release.ps1 也是讀那一行）。
androidComponents {
	onVariants(selector().withBuildType("debug")) { variant ->
		val testVersionName = project.findProperty("testVersionName") as String? ?: return@onVariants
		variant.outputs.forEach { it.versionName.set(testVersionName) }
	}
}

// debug 版（applicationId 有 .dev）在 google-services.json 裡沒有對應的設定，處理會失敗；
// 把這個 task 改成只刪除自己的輸出，Firebase 不初始化、Analytics 全部 no-op（事件仍會印到 logcat）。
// 不能只設 enabled = false：之前建置留下的 values.xml（含 google_app_id）會原封不動被合併進去。
tasks.configureEach {
	if (name == "processDebugGoogleServices") {
		actions.clear()
		doLast { outputs.files.forEach { it.deleteRecursively() } }
	}
}

dependencies {
	val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
	implementation(composeBom)

	implementation("androidx.core:core-ktx:1.19.1")
	implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.11.0")
	implementation("androidx.activity:activity-compose:1.13.0")

	implementation("androidx.compose.ui:ui")
	implementation("androidx.compose.ui:ui-graphics")
	implementation("androidx.compose.material3:material3")
	implementation("androidx.compose.material:material-icons-extended")

	// @Preview 標註（編譯期）與設計面板渲染（僅 debug，避免打進正式包）
	implementation("androidx.compose.ui:ui-tooling-preview")
	debugImplementation("androidx.compose.ui:ui-tooling")

	// 台灣腔 MeloTTS 中文端上推論引擎（自建 fork，含 generateFromTokens 繞過內建 g2p 餵音素）：
	//   - .so 放在 app/src/main/jniLibs/arm64-v8a/（libsherpa-onnx-jni.so + libonnxruntime.so）
	//   - Kotlin API 直接放原始碼 com/k2fsa/sherpa/onnx/Tts.kt（非 JitPack aar，避免類別衝突）
	implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")

	// 匿名使用數據：Firebase Analytics（GA4），與 kid-puzzle 同一個 Firebase 專案／GA 資源。
	// 離線時 SDK 會把事件存在本機，連線後自動補傳。
	implementation(platform("com.google.firebase:firebase-bom:34.19.0"))
	implementation("com.google.firebase:firebase-analytics")
	// play-services 遞移帶進舊版 fragment（1.1.0），release 的 lint 會因 ActivityResult API 報錯；明確指定新版
	implementation("androidx.fragment:fragment:1.8.9")
}
