package com.abstreamace.kidchoice.tts

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import java.io.File
import java.io.IOException

/**
 * 台灣腔 MeloTTS ONNX 模型的本機路徑管理。
 *
 * 模型為自家微調（yui 音色 + zhuyin 台灣腔 g2p），暫時內嵌在 app assets/taiwan-tts/：
 *   - model.onnx：VITS 聲學模型（約 61 MB；2026-12-01 起為 Vocos 解碼器＋逐段回音消除的混合量化版，見 CLAUDE.md）
 *   - tokens.txt：音素 token 表（音素字串→id，給 zhuyin 接合對齊用）
 *
 * 因為走 fork 的 generateFromTokens（繞過 sherpa 內建 g2p），**不需要** lexicon/dict/fst，
 * 文字→音素由 app 端的 Kotlin zhuyin 完成。
 *
 * sherpa-onnx 需要檔案路徑（不能直接讀 assets），故啟動時把 assets 複製到 filesDir。
 *
 * **版本戳記**：複製完成後寫入 [STAMP_FILE]，內容為 App 的 `lastUpdateTime`。
 * App 每次安裝／更新（含 Android Studio 重灌）時間都會變，戳記不符就整批重新複製，
 * 確保換模型後不會繼續跑 filesDir 裡的舊模型（以前必須先 adb uninstall 才會換）。
 * 戳記最後才寫，複製到一半被中斷也不會被誤判為就緒。
 */
class ModelManager(private val context: Context) {

	companion object {
		const val ASSET_DIR = "taiwan-tts"
		const val MODEL_DIR_NAME = "taiwan-tts"
		private const val STAMP_FILE = "asset.stamp"
		private val FILES = listOf("model.onnx", "tokens.txt", "opencpop-strict.txt", "lexicon_en.txt")
	}

	/** 模型在 app 私有檔案區的目錄。 */
	val modelDir: File
		get() = File(context.filesDir, MODEL_DIR_NAME)

	val modelOnnx: String get() = File(modelDir, "model.onnx").absolutePath
	val tokens: String get() = File(modelDir, "tokens.txt").absolutePath
	// 拼音音節→音素對照（zhuyin 接合用）
	val opencpop: String get() = File(modelDir, "opencpop-strict.txt").absolutePath
	// 英文詞→音素+聲調（夾雜英文用，格式：詞 音素... | 聲調...）
	val lexiconEn: String get() = File(modelDir, "lexicon_en.txt").absolutePath

	private val stampFile: File
		get() = File(modelDir, STAMP_FILE)

	/** 目前安裝版本的戳記：App 最後一次安裝／更新的時間。 */
	private fun currentStamp(): String {
		val pm = context.packageManager
		val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
			pm.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0))
		} else {
			@Suppress("DEPRECATION")
			pm.getPackageInfo(context.packageName, 0)
		}
		return info.lastUpdateTime.toString()
	}

	/** 模型是否已就緒：檔案齊全，且是這個安裝版本複製出來的。 */
	fun isReady(): Boolean =
		FILES.all { File(modelDir, it).exists() } &&
			stampFile.exists() && stampFile.readText() == currentStamp()

	/**
	 * 確保模型就緒：戳記不符（首次執行或 App 更新過）就從 assets 整批重新複製到 filesDir。
	 *
	 * @param onProgress 進度 0.0~1.0。
	 */
	@Throws(IOException::class)
	fun ensureModel(onProgress: (Float) -> Unit) {
		if (isReady()) {
			onProgress(1f)
			return
		}
		// 先刪戳記再複製：中途失敗時下次啟動必定重來
		stampFile.delete()
		modelDir.mkdirs()
		FILES.forEachIndexed { i, name ->
			copyFromAssets("$ASSET_DIR/$name", File(modelDir, name))
			onProgress((i + 1).toFloat() / FILES.size)
		}
		stampFile.writeText(currentStamp())
		if (!isReady()) {
			throw IOException("模型複製完成，但找不到預期檔案。")
		}
	}

	/** 先寫到暫存檔再改名，避免留下複製到一半的檔案。 */
	private fun copyFromAssets(assetPath: String, dest: File) {
		dest.parentFile?.mkdirs()
		val tmp = File(dest.parentFile, dest.name + ".tmp")
		context.assets.open(assetPath).use { input ->
			tmp.outputStream().use { output ->
				input.copyTo(output, bufferSize = 256 * 1024)
			}
		}
		if (!tmp.renameTo(dest)) {
			dest.delete()
			if (!tmp.renameTo(dest)) {
				throw IOException("無法寫入 ${dest.name}")
			}
		}
	}
}
