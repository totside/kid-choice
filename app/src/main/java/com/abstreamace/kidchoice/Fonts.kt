package com.abstreamace.kidchoice

import android.content.Context
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily

/**
 * 選擇畫面用的楷體字型：合併字型 [R.font.kai_merged]（單一 TTF）。
 * 字型檔放在 res/font/（編譯期資源），以資源 ID 載入——好處是 Android Studio 的
 * @Preview 設計面板也讀得到（assets 在預覽環境讀不到，res/font 可以）。
 *
 * kai_merged.ttf 由 tools/merge_font.py 產生：以芫荽 Iansui（台灣教育部標準字體）為基底，
 * 缺字以霞鶩文楷 TC Regular 補齊（字重相近，補字不突兀）。芫荽有的字一律以芫荽為準。
 *
 * 為何用合併而非 Compose 的 FontFamily fallback 鏈：Compose 多字型鏈只處理「整個字型載入
 * 失敗」，不做「逐字補字」；芫荽缺字時會直接退系統字而非退到霞鶩。故須在字型層真正合併。
 * 字型更新時，重跑 tools/merge_font.py 重新產生 kai_merged.ttf 即可。
 */
object Fonts {
	@Volatile
	private var kaiFamily: FontFamily? = null

	/** 取得楷體 FontFamily（首次呼叫時建立，之後快取） */
	fun kai(context: Context): FontFamily {
		return kaiFamily ?: synchronized(this) {
			kaiFamily ?: FontFamily(
				Font(R.font.kai_merged)
			).also { kaiFamily = it }
		}
	}
}
