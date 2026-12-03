package com.abstreamace.kidchoice.tts

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import com.abstreamace.kidchoice.zhuyin.NumberToChinese
import com.abstreamace.kidchoice.zhuyin.ZhuyinDict
import com.abstreamace.kidchoice.zhuyin.ZhuyinPhonemizer
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig

/** 合成結果：完整波形樣本 + 取樣率，供快取使用（不涉及播放）。 */
data class SynthResult(val samples: FloatArray, val sampleRate: Int)

/**
 * 台灣腔 MeloTTS 引擎：文字→注音→音素→波形，全在 app 端完成。
 *
 * g2p 走自家 zhuyin（[ZhuyinDict] 斷詞+變調 → [ZhuyinPhonemizer] 注音轉音素 id），
 * 合成走 fork 的 [OfflineTts.generateFromTokens]（繞過 sherpa 內建普通話 g2p）。
 * 這是台灣腔咬字能正確進到模型的關鍵路徑。
 *
 * 本類別只負責「合成」與「播放」，**不做快取決策**（快取邏輯在 [TtsCache]）：
 * - [speakDirect]：即時合成 + 串流播放，供快取未命中時的 fallback。
 * - [synthesize]：只合成、回傳完整樣本不播放，供背景預生成快取用。
 * - [playSamples]：直接播放已知樣本，供快取命中路徑用。
 */
class TtsEngine(
	modelManager: ModelManager,
	private val zhuyinDict: ZhuyinDict,
) {

	companion object {
		// 給小朋友聽的預設語速：比原速稍慢，方便聽清楚每個字。
		private const val DEFAULT_SPEED = 0.85f
	}

	private val tts: OfflineTts

	/**
	 * 目前的播放 track。播放在背景執行緒，[stop] 可能從主執行緒或另一次點擊的執行緒呼叫，
	 * 所以建立／替換／釋放都要在 [trackLock] 內；耗時的 write 在鎖外，才能被新的點擊打斷。
	 * 被別的執行緒 release 掉的 track 再 play/write 會丟 IllegalStateException，一律接住。
	 */
	private val trackLock = Any()
	@Volatile
	private var audioTrack: AudioTrack? = null

	private val phonemizer = ZhuyinPhonemizer(
		tokensPath = modelManager.tokens,
		opencpopPath = modelManager.opencpop,
		lexiconEnPath = modelManager.lexiconEn,
	)

	val sampleRate: Int
		get() = tts.sampleRate()

	init {
		// 走 fork 的 generateFromTokens（文字→音素由 app 端 zhuyin 完成），
		// 故 lexicon/tokens/dictDir 全部留空 → 觸發 fork 的 InitFrontend early-return，
		// 不建內建 g2p frontend（也不需要 lexicon/dict/fst 檔）。
		// 模型的 tokens.txt 由 TtsEngine 自己讀（tokenToId），與這裡的 vits config 無關。
		val vits = OfflineTtsVitsModelConfig(
			model = modelManager.modelOnnx,
			lexicon = "",
			tokens = "",
			noiseScale = 0.667f,
			noiseScaleW = 0.8f,
			lengthScale = 1.0f,
		)
		val modelConfig = OfflineTtsModelConfig(
			vits = vits,
			numThreads = 2,
			debug = false,
			provider = "cpu",
		)
		val config = OfflineTtsConfig(model = modelConfig)
		tts = OfflineTts(assetManager = null, config = config)
	}

	/** 文字 →[zhuyin annotate 斷詞+變調]→ 逐字注音 →[phonemizer]→ 音素 id+聲調 id。轉不出回 null。 */
	private fun textToTokens(text: String): Pair<LongArray, LongArray>? {
		if (text.isBlank()) return null
		// 只在朗讀路徑把阿拉伯數字轉成中文（數量式），否則查不到注音會被略過、整段數字消音。
		// 顯示端（字旁注音）不走這裡，故畫面上仍呈現原本輸入的阿拉伯數字。
		val annotated = zhuyinDict.annotate(NumberToChinese.convert(text))
		val chars = annotated.map { it.char }
		val readings = annotated.map { it.zhuyin }
		val (tokenIds, toneIds) = phonemizer.toTokenIds(chars, readings)
		if (tokenIds.isEmpty()) return null
		return tokenIds to toneIds
	}

	/**
	 * 即時合成 + 串流播放。**不查快取**，語意上只給 [TtsCache] 未命中時的 fallback 用
	 * （正常流程不會走到，因為選項頁會先預生成全部選項）。
	 *
	 * @param text 要朗讀的中文（可含英文／標點）。
	 * @param speed 語速倍率，1.0 為原速；預設 [DEFAULT_SPEED] 稍慢方便小朋友聽清楚。
	 */
	fun speakDirect(text: String, speed: Float = DEFAULT_SPEED) {
		val (tokenIds, toneIds) = textToTokens(text) ?: return

		val track = startTrack(tts.sampleRate()) ?: return

		// callback：native 每產生一段波形就回吐播放。WRITE_BLOCKING 自然反壓。
		// 刻意用顯式 Function1 匿名物件、回傳裝箱 Int（非 lambda）：sherpa JNI 用反射找
		// invoke([F)Ljava/lang/Integer;，lambda 會被 R8 特化成 invoke([F)I 導致 NoSuchMethodError。
		val callback = object : Function1<FloatArray, Int> {
			override fun invoke(samples: FloatArray): Int {
				if (audioTrack !== track) return 0
				return try {
					track.write(samples, 0, samples.size, AudioTrack.WRITE_BLOCKING)
					1
				} catch (_: IllegalStateException) {
					0
				}
			}
		}

		val config = GenerationConfig(sid = 0, speed = speed)
		tts.generateFromTokens(tokens = tokenIds, tones = toneIds, config = config, callback = callback)
		finishTrack(track)
	}

	/**
	 * 只合成、不播放：回傳完整樣本與取樣率，供快取使用。
	 * 在呼叫端的背景協程執行（耗 CPU）。轉不出回 null。
	 */
	fun synthesize(text: String, speed: Float = DEFAULT_SPEED): SynthResult? {
		val (tokenIds, toneIds) = textToTokens(text) ?: return null
		val config = GenerationConfig(sid = 0, speed = speed)
		// callback = null：fork 版仍會回傳完整 GeneratedAudio(samples, sampleRate)。
		val audio = tts.generateFromTokens(tokens = tokenIds, tones = toneIds, config = config, callback = null)
		return SynthResult(audio.samples, audio.sampleRate)
	}

	/** 直接播放已知樣本（快取命中路徑）：一次性寫入整段，不需要串流。 */
	fun playSamples(samples: FloatArray, sampleRate: Int) {
		val track = startTrack(sampleRate) ?: return
		try {
			track.write(samples, 0, samples.size, AudioTrack.WRITE_BLOCKING)
		} catch (_: IllegalStateException) {
			// 播放途中被新的點擊打斷並釋放
		}
		finishTrack(track)
	}

	/** 停掉舊的、建立並開始新的 track；建立失敗（音訊資源不足等）回 null，不朗讀但不閃退。 */
	private fun startTrack(rate: Int): AudioTrack? = synchronized(trackLock) {
		stopLocked()
		try {
			buildTrack(rate).also {
				audioTrack = it
				it.play()
			}
		} catch (_: Exception) {
			stopLocked()
			null
		}
	}

	/** 正常寫完：仍是目前的 track 才 stop（串流模式的 stop 會把緩衝播完）；留待下次 [stop] 釋放。 */
	private fun finishTrack(track: AudioTrack) {
		synchronized(trackLock) {
			if (audioTrack === track) {
				try {
					track.stop()
				} catch (_: IllegalStateException) {
				}
			}
		}
	}

	private fun buildTrack(rate: Int): AudioTrack {
		// 串流播放：buffer 取系統最小值的數倍，足夠平順又不增加起播延遲
		val bufferSize = AudioTrack.getMinBufferSize(
			rate,
			AudioFormat.CHANNEL_OUT_MONO,
			AudioFormat.ENCODING_PCM_FLOAT,
		).coerceAtLeast(4096) * 2

		return AudioTrack.Builder()
			.setAudioAttributes(
				AudioAttributes.Builder()
					.setUsage(AudioAttributes.USAGE_MEDIA)
					.setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
					.build(),
			)
			.setAudioFormat(
				AudioFormat.Builder()
					.setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
					.setSampleRate(rate)
					.setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
					.build(),
			)
			.setBufferSizeInBytes(bufferSize)
			.setTransferMode(AudioTrack.MODE_STREAM)
			.build()
	}

	/** 停止當前播放並釋放 AudioTrack。 */
	fun stop() {
		synchronized(trackLock) { stopLocked() }
	}

	private fun stopLocked() {
		audioTrack?.run {
			try {
				if (playState != AudioTrack.PLAYSTATE_STOPPED) stop()
			} catch (_: IllegalStateException) {
				// 尚未 play 過或已釋放，忽略
			}
			release()
		}
		audioTrack = null
	}

	/** 釋放 native 資源。 */
	fun release() {
		stop()
		tts.release()
	}
}
