package com.abstreamace.kidchoice

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontSynthesis
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.animation.core.tween
import androidx.compose.ui.tooling.preview.Preview
import com.abstreamace.kidchoice.zhuyin.ZhuyinChar

/** 選擇畫面用的楷體字型，由 ChoiceScreen 頂層提供給各文字元件 */
private val LocalKaiFont = staticCompositionLocalOf<FontFamily> { FontFamily.Default }

/** 選項之間垂直粗分割線的寬度 */
private val DIVIDER_WIDTH = 4.dp

/**
 * 向左滑手勢的最小水平位移（佔畫面寬度的比例）：向左超過此距離才視為「結束」。
 * 原本固定 80dp，小朋友仍太容易誤觸，改為至少半個螢幕寬。
 */
private const val SWIPE_LEFT_THRESHOLD_FRACTION = 0.5f

/** 判定為滑動（而非單擊）所需的最小水平位移（dp），用來與單擊互斥 */
private const val SWIPE_MIN_DISTANCE_DP = 24

/**
 * 產生「緊湊」文字樣式：關閉字型固有 padding 並修剪首尾行距留白，
 * 使單行/單字文字的實際佔用高度等於指定的 [lineHeight]。
 * 用於壓縮直書大字與注音符號的垂直堆疊高度。
 */
private fun compactTextStyle(lineHeight: androidx.compose.ui.unit.TextUnit) = TextStyle(
	lineHeight = lineHeight,
	platformStyle = PlatformTextStyle(includeFontPadding = false),
	lineHeightStyle = LineHeightStyle(
		alignment = LineHeightStyle.Alignment.Center,
		trim = LineHeightStyle.Trim.Both
	)
)

/**
 * 大字與橫排數字用的樣式：在 [compactTextStyle] 之上禁止系統合成字重。
 * 手機開了「粗體文字」（Android 12 以上）時，Compose 會把要求的字重加 300，而楷體只有 400
 * 一種字重，系統就人工加粗筆畫，國字糊在一起。注音刻意靠合成加粗，所以不套用這個樣式。
 */
private fun bigCharTextStyle(lineHeight: androidx.compose.ui.unit.TextUnit) =
	compactTextStyle(lineHeight).copy(fontSynthesis = FontSynthesis.None)

/**
 * 給小朋友看的全螢幕選擇畫面。
 * - 各選項橫向等分，之間以垂直粗線分割
 * - 每個選項以直書（逐字由上而下）顯示
 * - 點選某區塊：TTS 朗讀，並在點擊處浮現一個橘色圓點（約 2cm），10 秒內慢慢淡出
 * - 整個畫面向左滑：結束並回到設定畫面
 *   （原本是三指點擊，但小朋友很容易誤觸三指，改成向左滑更不易誤觸且單手可做）
 *
 * 觸控判定採集中式：追蹤單指從落下到放開的水平位移。放開時若「向左位移
 * 超過畫面寬度 × [SWIPE_LEFT_THRESHOLD_FRACTION]」視為滑動結束手勢（不朗讀）；
 * 否則（幾乎未移動）視為單擊，依落點所在區塊朗讀。如此單擊與滑動互斥。
 */
@Composable
fun ChoiceScreen(
	options: List<ChoiceOption>,
	onSpeak: (String) -> Unit,
	onFinish: () -> Unit,
	/** 點選某個區塊時通知（[slot] 從 0 起算），給匿名使用數據用 */
	onTap: (slot: Int) -> Unit = {}
) {
	// 整個 Row 的寬度（px），用來把觸點 x 座標換算成區塊索引
	var rowWidthPx by remember { mutableIntStateOf(0) }

	// 楷體字型，提供給畫面內所有文字（大字、注音、聲調）
	val context = LocalContext.current
	val kaiFont = remember { Fonts.kai(context) }

	// 圓點半徑（實體約 1cm，直徑約 2cm）：用螢幕實體 DPI 換算，
	// 而非用 dp（dp 不等於實體長度）。1 吋 = 2.54cm，故 1cm 的像素數 = xdpi / 2.54。
	val dotRadiusPx = remember(context) {
		context.resources.displayMetrics.xdpi / 2.54f
	}

	// 最近一次點擊的圓點：位置與淡出進度。alpha 由 Animatable 在 10 秒內從 0.7 → 0。
	var dotCenter by remember { mutableStateOf(Offset.Unspecified) }
	val dotAlpha = remember { Animatable(0f) }
	// 每次點擊用遞增的 token 觸發新一輪淡出動畫（即使連點同一處也會重置）。
	var tapToken by remember { mutableIntStateOf(0) }

	LaunchedEffect(tapToken) {
		if (tapToken > 0) {
			dotAlpha.snapTo(0.7f)
			dotAlpha.animateTo(0f, animationSpec = tween(durationMillis = 10000))
		}
	}

	CompositionLocalProvider(LocalKaiFont provides kaiFont) {
	// 外層 Box：承載觸控與白底，並在最上層疊一張 Canvas 畫淡出圓點。
	// 觸控與 Canvas 共用同一座標系（整個畫面），故落點座標可直接拿來畫圓。
	Box(
		modifier = Modifier
			.fillMaxSize()
			.background(Color.White)
			.onSizeChanged { rowWidthPx = it.width }
			.pointerInput(options, rowWidthPx) {
				// awaitEachGesture 會以「第一指落下 → 所有手指放開」為一個完整手勢單元，
				// 並由框架自動界定手勢邊界、接續下一個手勢，
				// 因此不會發生手寫排空迴圈把下一次點擊的 down 吞掉的競態（奇偶交替 bug）。
				val swipeThresholdPx = size.width * SWIPE_LEFT_THRESHOLD_FRACTION
				val swipeMinDistancePx = SWIPE_MIN_DISTANCE_DP.dp.toPx()
				awaitEachGesture {
					// 1) 第一根手指落下，記錄落點座標（x 供單擊判定區塊、整體供畫圓點用）
					val firstDown = awaitFirstDown(pass = PointerEventPass.Initial)
					val firstX = firstDown.position.x
					val firstPos = firstDown.position
					var lastX = firstX

					// 2) 追蹤第一指直到放開，記錄最終水平位移（多指觸控時只看第一指即可）
					while (true) {
						val e = awaitPointerEvent(PointerEventPass.Initial)
						val change = e.changes.firstOrNull { it.id == firstDown.id } ?: break
						lastX = change.position.x
						if (!change.pressed) break
					}

					val deltaX = lastX - firstX
					if (deltaX <= -swipeThresholdPx) {
						// 向左滑超過半個畫面寬：結束畫面，不朗讀
						onFinish()
					} else if (kotlin.math.abs(deltaX) < swipeMinDistancePx) {
						// 幾乎沒移動，視為單擊：依落點 x 找出對應區塊並朗讀，並在落點浮現淡出橘色圓點
						val count = options.size
						if (count > 0 && rowWidthPx > 0) {
							val slot = ((firstX / rowWidthPx) * count).toInt()
								.coerceIn(0, count - 1)
							dotCenter = firstPos
							tapToken++
							onTap(slot)
							onSpeak(options[slot].text)
						}
					}
					// 介於兩者之間（有移動但未達滑動閾值，或滑動距離不足/方向不對）：
					// 視為手滑，不觸發任何動作。

					// block 到此結束。剩餘的放開事件由 awaitEachGesture 內部消化，
					// 下一次點擊的 down 由下一輪 awaitFirstDown 正確接到。
					// 切勿在此自行迴圈等待手指放開——那會吞掉下一次點擊的 down 事件，
					// 造成點擊「奇偶交替」失效（單擊有效、下一次無效、再下一次又有效）。
				}
			}
	) {
		Row(modifier = Modifier.fillMaxSize()) {
			options.forEachIndexed { index, option ->
				OptionBlock(
					chars = option.chars,
					modifier = Modifier
						.weight(1f)
						.fillMaxHeight()
				)

				// 區塊之間加垂直粗分割線（最後一個之後不加）
				if (index < options.lastIndex) {
					Box(
						modifier = Modifier
							.width(DIVIDER_WIDTH)
							.fillMaxHeight()
							.background(Color(0xFF424242))
					)
				}
			}
		}

		// 點擊回饋：在落點畫一個橘色圓點（直徑約 2cm），alpha 隨 3 秒淡出。
		// 疊在所有選項之上；alpha 為 0 或位置未定時不繪製。
		if (dotCenter != Offset.Unspecified && dotAlpha.value > 0f) {
			Canvas(modifier = Modifier.fillMaxSize()) {
				drawCircle(
					color = Color(0xFFFF7F11),
					radius = dotRadiusPx,
					center = dotCenter,
					alpha = dotAlpha.value
				)
			}
		}
	}
	}
}

/**
 * 單一選項區塊：白底（模擬溝通用的白紙）+ 直書文字（字旁注音）。
 * 點擊偵測與回饋（橘色淡出圓點）由上層統一處理，區塊本身不做變色/放大。
 */
@Composable
private fun OptionBlock(
	chars: List<ZhuyinChar>,
	modifier: Modifier = Modifier
) {
	Box(
		modifier = modifier,
		contentAlignment = Alignment.Center
	) {
		VerticalText(
			chars = chars,
			modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
		)
	}
}

/** 國語聲調符號（一聲無符號，故不列入） */
private val TONE_MARKS = setOf('ˊ', 'ˇ', 'ˋ', '˙')

/**
 * 直書文字：逐字由上而下排列，每個字右側標注音。
 * 字數多時可垂直捲動。
 */
@Composable
private fun VerticalText(
	chars: List<ZhuyinChar>,
	modifier: Modifier = Modifier
) {
	// 依字數動態調整大字字級，字少時更大更醒目
	val fontSize = when {
		chars.size <= 2 -> 92.sp
		chars.size <= 4 -> 70.sp
		chars.size <= 6 -> 54.sp
		else -> 42.sp
	}

	// 把連續的阿拉伯數字位合併成一組，讓它們橫向並排、共佔一個垂直字位（其餘字維持逐字直書）。
	val units = remember(chars) { groupChars(chars) }

	Column(
		modifier = modifier.verticalScroll(rememberScrollState()),
		horizontalAlignment = Alignment.CenterHorizontally
	) {
		units.forEach { unit ->
			when (unit) {
				is DisplayUnit.Single -> RubyChar(
					char = unit.zc.char,
					zhuyin = unit.zc.zhuyin,
					charFontSize = fontSize
				)
				is DisplayUnit.Number -> NumberRow(
					digits = unit.digits,
					charFontSize = fontSize
				)
			}
		}
	}
}

/** 直書排版的一個垂直單位：單一字（含注音），或一整組橫排的阿拉伯數字。 */
private sealed interface DisplayUnit {
	data class Single(val zc: ZhuyinChar) : DisplayUnit
	data class Number(val digits: String) : DisplayUnit
}

/** 一個字是否為「無注音的單一阿拉伯數字」——這種才併入橫排數字群。 */
private fun ZhuyinChar.isPlainDigit(): Boolean =
	char.length == 1 && char[0] in '0'..'9' && zhuyin.isEmpty()

/** 把逐字序列切成顯示單位：連續阿拉伯數字併成一個 [DisplayUnit.Number]，其餘各自成 [DisplayUnit.Single]。 */
private fun groupChars(chars: List<ZhuyinChar>): List<DisplayUnit> {
	val out = ArrayList<DisplayUnit>(chars.size)
	var i = 0
	while (i < chars.size) {
		if (chars[i].isPlainDigit()) {
			val sb = StringBuilder()
			while (i < chars.size && chars[i].isPlainDigit()) {
				sb.append(chars[i].char)
				i++
			}
			out.add(DisplayUnit.Number(sb.toString()))
		} else {
			out.add(DisplayUnit.Single(chars[i]))
			i++
		}
	}
	return out
}

/**
 * 一組阿拉伯數字，橫向並排、共佔一個垂直字位（高度＝一個大字的 unitHeight）。
 * 中文字仍逐字直書，數字自己並排成一排（如「20」不再上下拆成「2」「0」）。
 * 位數多時等比縮小字級，避免在窄選項欄溢出。
 */
@Composable
private fun NumberRow(
	digits: String,
	charFontSize: androidx.compose.ui.unit.TextUnit
) {
	// 與 RubyChar 一致的字位高度，確保數字群與上下的中文字垂直間距相同。
	val unitHeight = charFontSize.value.dp * 1.0f
	// 依位數縮小：1~2 位維持原級；位數越多越小，讓整組寬度大致不超過約兩個字寬。
	val scale = when (digits.length) {
		in 0..2 -> 1.0f
		3 -> 0.72f
		4 -> 0.56f
		else -> 0.46f
	}
	val numberFontSize = charFontSize * scale

	Box(
		modifier = Modifier.height(unitHeight),
		contentAlignment = Alignment.Center
	) {
		androidx.compose.material3.Text(
			text = digits,
			fontSize = numberFontSize,
			fontWeight = FontWeight.Normal,
			fontFamily = LocalKaiFont.current,
			color = Color(0xFF212121),
			textAlign = TextAlign.Center,
			style = bigCharTextStyle(numberFontSize),
			modifier = Modifier.wrapContentHeight(Alignment.CenterVertically, unbounded = true)
		)
	}
}

/**
 * 一個「大字 + 右側直排注音」的單位（仿傳統直排注音）。
 * 注音符號（不含聲調）由上而下排列；聲調符號依規則定位：
 * - 輕聲 ˙：放在注音欄正上方
 * - 二/三/四聲：放在注音欄右側中段
 */
@Composable
private fun RubyChar(
	char: String,
	zhuyin: String,
	charFontSize: androidx.compose.ui.unit.TextUnit
) {
	// 注音字級約為大字的 32%
	val zyFontSize = charFontSize * 0.32f

	// 拆出聲調與注音符號本體
	val tone = zhuyin.lastOrNull()?.takeIf { it in TONE_MARKS }
	val symbols = if (tone != null) zhuyin.dropLast(1) else zhuyin

	// 關鍵：把「字佔的版面高度」與「字的繪製空間」解耦，否則裁切與間距會綁在同一值上
	// （unitHeight 要 1.3 才不裁，但 1.3 間距又太大）。
	// - unitHeight：字在直書中實際佔的版面高度＝字間距（小→緊）。
	// - 大字 Text 用 wrapContentHeight(unbounded) 允許在不被裁切下溢出 unitHeight，
	//   故可把 unitHeight 設小（間距緊）而粗體字仍完整顯示、不被裁斷。
	val unitHeight = charFontSize.value.dp * 1.0f

	// 注音欄固定寬度＝左間距(0.5)＋符號寬(約 1 個 zyFontSize)。固定它（而非隨符號數縮放）
	// 的目的：讓「大字 Box」在 Row 中的水平位置與符號數無關地一致，故所有大字中心對齊同一
	// 垂直線。無注音字（英數）也保留同寬的空白佔位，才能跟有注音的中文字「大字對大字」置中，
	// 而非與「大字＋注音」的整體中心對齊（否則英數字會視覺偏右）。
	val zhuyinColumnWidth = zyFontSize.value.dp * 1.5f

	Row(
		verticalAlignment = Alignment.Top,
		modifier = Modifier.height(unitHeight)
	) {
		// 大字：在 unitHeight 版面盒內置中，但 unbounded 允許溢出以免粗體字被裁。
		// 中文字面在字身中略偏下，幾何置中後視覺重心偏低，故再以小幅負 y offset 上修。
		Box(
			modifier = Modifier.height(unitHeight),
			contentAlignment = Alignment.Center
		) {
			androidx.compose.material3.Text(
				text = char,
				fontSize = charFontSize,
				fontWeight = FontWeight.Normal,
				fontFamily = LocalKaiFont.current,
				color = Color(0xFF212121),
				textAlign = TextAlign.Center,
				style = bigCharTextStyle(charFontSize),
				modifier = Modifier
					.wrapContentHeight(Alignment.CenterVertically, unbounded = true)
			)
		}

		// 右側注音欄：固定寬度，無論該字有無注音都佔位（見上 zhuyinColumnWidth 註解）。
		// 左側 padding 把注音推離大字。用 unbounded wrapContentHeight 讓注音欄可溢出單元高度而不撐開 Row。
		Box(
			contentAlignment = Alignment.Center,
			modifier = Modifier
				.height(unitHeight)
				.width(zhuyinColumnWidth)
				.padding(start = zyFontSize.value.dp * 0.5f)
		) {
			// 只有中文字（有注音符號）才實際繪製符號與聲調；英數字僅保留空白佔位。
			if (symbols.isNotEmpty()) {
				// 注音符號串：符號以 SpaceEvenly 在 Column 高度內均勻分布。
				// 兩符號維持 unitHeight（與原本一致、較鬆）；三符號（含以上）改用
				// 略小的高度收緊字距，故只有三符號變緊、兩符號不變。輕聲不在此列。
				val symbolsColHeight =
					if (symbols.length >= 3) unitHeight * 0.82f else unitHeight
				Column(
					modifier = Modifier.height(symbolsColHeight),
					horizontalAlignment = Alignment.CenterHorizontally,
					verticalArrangement = Arrangement.SpaceEvenly
				) {
					symbols.forEach { s ->
						ZhuyinSymbol(s.toString(), zyFontSize)
					}
				}
				// 輕聲符號：緊貼在「第一個注音符號」正上方的小點（絕對定位，不參與符號均分）。
				// 與下方聲調符號對稱：聲調對齊最後符號(+offset)，輕聲對齊第一符號(-offset)。
				// 符號串 Column 在注音欄置中，第一符號(第 0 個)中心相對 Column 中心的偏移
				// = -colHeight × (n-1)/(2n)；再上挪約半個符號高度讓點落在第一符號正上方。
				// 故無論第一符號實際定位在哪（隨符號數變動），輕聲都跟著浮動。
				if (tone == '˙') {
					val n = symbols.length
					val colHeight = if (n >= 3) unitHeight * 0.82f else unitHeight
					val firstSymbolOffset = -colHeight * (n - 1) / (2 * n)
					androidx.compose.material3.Text(
						text = "˙",
						fontSize = zyFontSize,
						fontWeight = FontWeight.Bold,
						fontFamily = LocalKaiFont.current,
						color = Color(0xFF424242),
						textAlign = TextAlign.Center,
						style = compactTextStyle(zyFontSize),
						modifier = Modifier
							.align(Alignment.Center)
							.offset(y = firstSymbolOffset - zyFontSize.value.dp * 0.30f)
					)
				}
				// 二/三/四聲符號放在注音欄右側，對齊「最後一個注音符號」。
				// 符號串 Column（高 colHeight）在注音欄內「置中」（外層 Box=Center），
				// 故 Column 中心＝注音欄中心。SpaceEvenly 下，最後符號(第 n-1 個)中心
				// 相對 Column 中心的偏移 = colHeight × (n-1)/(2n)。
				// 聲調以 CenterEnd 為基準（自身已置中於注音欄中心），直接加此偏移即對齊
				// 最後符號中心，與符號數無關地保持固定關係。
				if (tone != null && tone != '˙') {
					val n = symbols.length
					val colHeight = if (n >= 3) unitHeight * 0.82f else unitHeight
					val lastSymbolOffset = colHeight * (n - 1) / (2 * n)
					val toneAdjust = when (tone) {
						'ˋ' -> zyFontSize.value.dp * -0.15f   // 四聲略往上
						'ˊ' -> zyFontSize.value.dp * -0.45f // 二聲略往上
						'ˇ' -> zyFontSize.value.dp * -0.30f // 三聲略往上
						else -> 0.dp
					}
					androidx.compose.material3.Text(
						text = tone.toString(),
						fontSize = zyFontSize,
						fontWeight = FontWeight.Bold,
						fontFamily = LocalKaiFont.current,
						color = Color(0xFF424242),
						modifier = Modifier
							.align(Alignment.CenterEnd)
							.offset(
								x = zyFontSize.value.dp * 0.55f,
								y = lastSymbolOffset + toneAdjust
							)
					)
				}
			}
		}
	}
}

/**
 * 單一注音符號：佔一個貼近字面的小固定高度（約字級 0.66，去除字型 padding 後的實際字身），
 * 符號以 unbounded 不裁切地溢出。符號間的距離由外層 Column 的 SpaceEvenly 依符號數量分配，
 * 故兩符號間距較鬆、三符號較緊，皆與大字高度對齊。
 */
@Composable
private fun ZhuyinSymbol(
	symbol: String,
	fontSize: androidx.compose.ui.unit.TextUnit
) {
	Box(
		modifier = Modifier.height(fontSize.value.dp * 0.66f),
		contentAlignment = Alignment.Center
	) {
		androidx.compose.material3.Text(
			text = symbol,
			fontSize = fontSize,
			fontWeight = FontWeight.Bold,
			fontFamily = LocalKaiFont.current,
			color = Color(0xFF424242),
			textAlign = TextAlign.Center,
			style = compactTextStyle(fontSize),
			modifier = Modifier.wrapContentHeight(Alignment.CenterVertically, unbounded = true)
		)
	}
}

// ─── Android Studio 設計面板預覽 ───────────────────────────────────────────
// 這些預覽僅用於在 IDE 內快速檢視「直書大字 + 字旁注音」的排版，不需裝置/模擬器。
// 字型由 res/font/ 載入（編譯期資源，預覽讀得到），故預覽即呈現真實楷體字面，
// 字身重心與實機一致——調 unitHeight / toneAdjust 等版面參數可放心以此為準。

/** 預覽專用：直接以資源 ID 建立楷體 FontFamily（不需執行期 Context）。
 *  與實機相同的合併字型（芫荽為主、霞鶩 Regular 補字），切換時跟著 Fonts.kai() 一起改。 */
private val previewKaiFont
	@Composable get() = FontFamily(Font(R.font.kai_merged))

/**
 * 單一選項區塊的預覽：用一組刻意挑選的字涵蓋排版邊界——
 * 一/二/三/四聲、輕聲、單注音符號、三注音符號、無注音字。
 */
@Preview(name = "選項區塊 · 直書注音", showBackground = true, widthDp = 200, heightDp = 600)
@Composable
private fun OptionBlockPreview() {
	CompositionLocalProvider(LocalKaiFont provides previewKaiFont) {
		OptionBlock(
			chars = listOf(
				ZhuyinChar("媽", "ㄇㄚ"),     // 一聲（無聲調符號）
				ZhuyinChar("學", "ㄒㄩㄝˊ"),  // 二聲 + 三注音符號
				ZhuyinChar("好", "ㄏㄠˇ"),     // 三聲
				ZhuyinChar("捭", "ㄅㄞˇ"),     // 芫荽缺字 → fallback 霞鶩 Regular（音同擺，比較補字字重）
				ZhuyinChar("謝", "ㄒㄧㄝˋ"),  // 四聲 + 三注音符號
				ZhuyinChar("的", "ㄉㄜ˙"),     // 輕聲
				ZhuyinChar("一", "ㄧ"),        // 單注音符號
				ZhuyinChar("A", ""),           // 無注音（非中文字）
				ZhuyinChar("2", ""),           // 阿拉伯數字：以下三位應橫排成「20」而非上下拆開
				ZhuyinChar("0", "")
			),
			modifier = Modifier.fillMaxHeight()
		)
	}
}

/**
 * 單字單位 [RubyChar] 的並排預覽：聚焦聲調與符號數對齊，是調整版面時最常看的視角。
 */
@Preview(name = "單字 · 各聲調對齊", showBackground = true)
@Composable
private fun RubyCharPreview() {
	CompositionLocalProvider(LocalKaiFont provides previewKaiFont) {
		Row(verticalAlignment = Alignment.Top) {
			RubyChar(char = "展", zhuyin = "ㄓㄢˇ", charFontSize = 70.sp)
			RubyChar(char = "覽", zhuyin = "ㄌㄢˇ", charFontSize = 70.sp)
			RubyChar(char = "館", zhuyin = "ㄍㄨㄢˇ", charFontSize = 70.sp)
			RubyChar(char = "嗎", zhuyin = "ㄇㄚ˙", charFontSize = 70.sp)
		}
	}
}
