"""把選擇畫面用的合併楷體切成多個 woff2，給網頁版用（web/generated/font/）。

合併字型 app/src/main/res/font/kai_merged.ttf 約 16MB、25600 多字，整個下載太大。
這裡依 Unicode 碼位排序後每 CHUNK 個字切成一份 woff2，並產生 kai.css：
每份各寫一個 @font-face 並標上 unicode-range，瀏覽器只會下載畫面上實際用到的那幾份。

- ASCII、注音符號與聲調符號放在第一份（幾乎每個畫面都會用到）。
- 不保留 hinting（網頁上幾乎沒有作用，檔案小很多）。
- 檔名帶內容雜湊（kai-00.<雜湊>.woff2）：Service Worker 對字型用「先看快取」，字型換了檔名就會變，不會讀到舊的。
- 輸出資料夾不進 git，字型或腳本改了就重跑。

用法（專案根目錄）：uv run --no-project --with fonttools --with brotli python tools/web_font.py
"""

import hashlib
import io
import shutil
from pathlib import Path

from fontTools import subset
from fontTools.ttLib import TTFont

ROOT = Path(__file__).resolve().parents[1]
SRC = ROOT / "app/src/main/res/font/kai_merged.ttf"
OUT = ROOT / "web/generated/font"
FAMILY = "KidChoice Kai"
CHUNK = 320

# 第一份固定包含的範圍：ASCII、注音符號（含擴充）、聲調符號
FIRST = set(range(0x20, 0x7F)) | set(range(0x3100, 0x3130)) | set(range(0x31A0, 0x31C0)) | {0x02C7, 0x02CA, 0x02CB, 0x02D9}


def ranges(cps: list[int]) -> str:
	"""把排序過的碼位壓成 unicode-range 的寫法（連續的寫成 U+XXXX-YYYY）。"""
	out = []
	start = prev = cps[0]
	for cp in cps[1:]:
		if cp == prev + 1:
			prev = cp
			continue
		out.append(f"U+{start:X}" if start == prev else f"U+{start:X}-{prev:X}")
		start = prev = cp
	out.append(f"U+{start:X}" if start == prev else f"U+{start:X}-{prev:X}")
	return ", ".join(out)


def main() -> None:
	data = SRC.read_bytes()
	cmap = TTFont(io.BytesIO(data), lazy=True).getBestCmap()
	all_cps = sorted(cmap.keys())
	first = sorted(cp for cp in all_cps if cp in FIRST)
	rest = [cp for cp in all_cps if cp not in FIRST]
	groups = [first] + [rest[i:i + CHUNK] for i in range(0, len(rest), CHUNK)]

	if OUT.exists():
		shutil.rmtree(OUT)
	OUT.mkdir(parents=True)

	options = subset.Options()
	options.flavor = "woff2"
	options.hinting = False
	options.layout_features = ["*"]
	options.name_IDs = ["*"]
	options.notdef_outline = True

	css = [f"/* 由 tools/web_font.py 產生，請勿手動修改。來源：{SRC.name}，共 {len(all_cps)} 字、{len(groups)} 份 */"]
	total = 0
	for i, cps in enumerate(groups):
		font = TTFont(io.BytesIO(data))
		sub = subset.Subsetter(options)
		sub.populate(unicodes=cps)
		sub.subset(font)
		font.flavor = "woff2"
		buf = io.BytesIO()
		font.save(buf)
		blob = buf.getvalue()
		name = f"kai-{i:02d}.{hashlib.md5(blob).hexdigest()[:8]}.woff2"
		(OUT / name).write_bytes(blob)
		size = len(blob)
		total += size
		css.append(
			"@font-face {\n"
			f'\tfont-family: "{FAMILY}";\n'
			f'\tsrc: url("{name}") format("woff2");\n'
			"\tfont-display: block;\n"
			f"\tunicode-range: {ranges(cps)};\n"
			"}"
		)
		print(f"{name}：{len(cps)} 字，{size / 1024:.0f} KB")

	(OUT / "kai.css").write_text("\n".join(css) + "\n", encoding="utf-8")
	print(f"完成：{len(groups)} 份，合計 {total / 1024 / 1024:.1f} MB → {OUT.relative_to(ROOT)}")


if __name__ == "__main__":
	main()
