#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
合併選擇畫面用的楷體字型：以「芫荽 Iansui」為基底（台灣教育部標準字體），
把芫荽缺、而「霞鶩文楷 TC Regular」有的字符補進來，輸出單一 TTF。

設計決策（詳見專案 CLAUDE.md「楷體字型」段）：
- 主字型＝芫荽：教育部標準字體，符合學習識字需求；芫荽有的字一律以芫荽為準（不被覆蓋）。
- 補字來源＝霞鶩 Regular（非 Light）：字重接近芫荽 SemiBold，補進來的字粗細不突兀。
- 字集＝兩者聯集（霞鶩有的全補齊）。
- 兩字型 unitsPerEm 皆為 1000（同源 Klee One），輪廓座標系一致，無需縮放。

為什麼不用 Compose 的 FontFamily fallback 鏈：Compose 的多字型鏈只處理「整個字型載入
失敗」，不做「逐字補字」(per-glyph fallback)；芫荽載入成功但缺字時會直接退系統字、
而非退到鏈中的霞鶩。故必須在字型層真正合併。

依賴：fontTools。建議以 `uv run --with fonttools python tools/merge_font.py` 執行，
不污染系統環境。輸出覆蓋 app/src/main/res/font/kai_merged.ttf。
"""

import os
import sys

sys.stdout.reconfigure(encoding="utf-8")

from fontTools.ttLib import TTFont
from fontTools.merge import Merger
from fontTools.subset import Subsetter, Options as SubsetOptions

# 路徑（相對於專案根目錄）
HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
FONT_DIR = os.path.join(ROOT, "app", "src", "main", "res", "font")

# 來源字型放在 tools/（與本腳本同目錄），不進 APK；只有合併產物放 res/font/。
BASE_FONT = os.path.join(HERE, "iansui_regular.ttf")              # 主：芫荽
SUPPLEMENT_FONT = os.path.join(HERE, "lxgw_wenkai_tc_regular.ttf")  # 補：霞鶩 Regular
OUTPUT_FONT = os.path.join(FONT_DIR, "kai_merged.ttf")

# 合併後字型的家族名稱（避免與來源字型「保留名稱」衝突，OFL 要求衍生字型改名）
MERGED_FAMILY = "KidChoice Kai Merged"


def char_set(font: TTFont) -> set:
	"""取得字型 cmap 涵蓋的 Unicode 碼位集合"""
	return set(font.getBestCmap().keys())


def main() -> None:
	for p in (BASE_FONT, SUPPLEMENT_FONT):
		if not os.path.exists(p):
			sys.exit(f"找不到字型：{p}")

	base = TTFont(BASE_FONT)
	supp = TTFont(SUPPLEMENT_FONT)

	# unitsPerEm 必須一致，否則補進來的字大小會不對
	upm_base = base["head"].unitsPerEm
	upm_supp = supp["head"].unitsPerEm
	if upm_base != upm_supp:
		sys.exit(f"unitsPerEm 不一致（芫荽={upm_base}, 霞鶩={upm_supp}），需縮放，腳本未支援。")

	base_chars = char_set(base)
	supp_chars = char_set(supp)

	# 要從霞鶩補進來的字＝霞鶩有、芫荽沒有的字
	to_add = sorted(supp_chars - base_chars)
	print(f"芫荽字數：{len(base_chars)}")
	print(f"霞鶩字數：{len(supp_chars)}")
	print(f"需從霞鶩補入：{len(to_add)} 字")
	if not to_add:
		print("芫荽已涵蓋霞鶩全部字符，無需補字。")
		return

	# 1) 把霞鶩子集化成「只含要補的字」。子集化後與芫荽字符無交集，
	#    Merger 合併時不會發生字符衝突、也不會覆蓋到芫荽既有字。
	opt = SubsetOptions()
	opt.glyph_names = False
	opt.recalc_bounds = True
	opt.recalc_timestamp = False
	opt.drop_tables = []          # 保留輪廓相關表
	opt.notdef_outline = True
	opt.layout_features = []      # 補字不需保留複雜 OpenType 排版特性，求穩
	subsetter = Subsetter(options=opt)
	subsetter.populate(unicodes=to_add)
	subsetter.subset(supp)

	# 2) 用 Merger 合併（base 在前，優先；supp 子集只含 base 沒有的字）
	#    Merger 需要檔案路徑，故先把子集化後的霞鶩寫到暫存檔。
	tmp_supp = os.path.join(FONT_DIR, "_supp_subset_tmp.ttf")
	supp.save(tmp_supp)
	base.save(_tmp_base := os.path.join(FONT_DIR, "_base_tmp.ttf"))

	merger = Merger()
	merged = merger.merge([_tmp_base, tmp_supp])

	# 3) 改名（OFL：衍生字型不得沿用「芫荽 / Iansui / 霞鶩 / LXGW」等保留名）
	_rename(merged, MERGED_FAMILY)

	merged.save(OUTPUT_FONT)

	# 清理暫存
	for t in (tmp_supp, _tmp_base):
		try:
			os.remove(t)
		except OSError:
			pass

	merged_chars = len(char_set(TTFont(OUTPUT_FONT)))
	print(f"已輸出：{OUTPUT_FONT}")
	print(f"合併後字數：{merged_chars}")
	print(f"檔案大小：{os.path.getsize(OUTPUT_FONT) / 1024 / 1024:.1f} MB")


def _rename(font: TTFont, family: str) -> None:
	"""把 name 表中的家族／全名改成新名稱，符合 OFL 衍生字型改名要求"""
	name = font["name"]
	# nameID：1=Family, 2=Subfamily, 4=Full, 6=PostScript
	subfamily = "Regular"
	full = family
	ps = family.replace(" ", "") + "-Regular"
	for rec in name.names:
		if rec.nameID == 1:
			rec.string = family
		elif rec.nameID == 2:
			rec.string = subfamily
		elif rec.nameID == 4:
			rec.string = full
		elif rec.nameID == 6:
			rec.string = ps
	# 也設定 typographic family（16/17），確保各平台一致
	name.setName(family, 16, 3, 1, 0x409)
	name.setName(subfamily, 17, 3, 1, 0x409)


if __name__ == "__main__":
	main()
