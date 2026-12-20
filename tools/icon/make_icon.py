"""從一張「主體＋純色背景」的方形圖（tools/icon/source.jpg）產生 Android 的 adaptive icon 與舊版圖示。

做法：
1. 背景色取四角的平均。與背景同色調、只是比較暗的像素視為陰影，轉成半透明黑色
   （疊回背景色上與原圖相同）；接近背景色的視為透明；其餘（泡泡本體、勾勾）不透明。
2. 以主體（不含陰影）的外框中心為準，縮放到主體完整落在 adaptive icon 的安全範圍
   （108dp 畫布中央直徑 66dp 的圓）內，SAFE_MARGIN 再留一點餘裕。
3. 輸出：
   - mipmap-*/ic_launcher_foreground.png：前景（108dp：mdpi 108px … xxxhdpi 432px）
   - mipmap-*/ic_launcher_monochrome.png：主題圖示用的單色剪影（主體，勾勾鏤空）
   - values/ic_launcher_background.xml：背景色
   - mipmap-*/ic_launcher.png、ic_launcher_round.png：Android 7 以下用的完整圖示（48dp，圓角方形／圓形）
   - web/public/icon-*.png、apple-touch-icon.png：網頁版（PWA）的圖示，見檔案最後
用法（專案根目錄）：uv run --no-project --with pillow --with numpy --with scipy python tools/icon/make_icon.py
只產生網頁版圖示（不動 Android 的檔案）：在指令最後加上 --web-only
"""

import sys
from pathlib import Path

import numpy as np
from PIL import Image, ImageDraw
from scipy import ndimage

ROOT = Path(__file__).resolve().parents[2]
SRC = Path(__file__).with_name("source.jpg")
RES = ROOT / "app/src/main/res"
DENSITIES = {"mdpi": 1, "hdpi": 1.5, "xhdpi": 2, "xxhdpi": 3, "xxxhdpi": 4}
SAFE_DIAMETER = 66 / 108  # adaptive icon 的安全範圍（相對畫布）
SAFE_MARGIN = 0.97  # 主體最遠點距離安全圓邊界再縮一點
WORK = 1024  # 中間處理的畫布邊長

img = np.asarray(Image.open(SRC).convert("RGB")).astype(np.float32) / 255
h, w, _ = img.shape
corners = np.concatenate([img[:40, :40].reshape(-1, 3), img[:40, -40:].reshape(-1, 3), img[-40:, :40].reshape(-1, 3), img[-40:, -40:].reshape(-1, 3)])
bg = corners.mean(0)

# 每個像素相對背景色的比例：陰影＝各通道比例相近且 < 1
ratio = img / bg
rmean = ratio.mean(-1)
rspread = ratio.max(-1) - ratio.min(-1)
# 主體（不含陰影）：不是背景色調的最大連通區塊，內部的洞補滿。
# 只取最大的一塊：背景裡有上千個 JPEG 雜訊造成的小色塊，不能當成主體（否則縮放比例會被算錯、前景也會出現雜點）
# 也要跟背景色差得夠多：泡泡上方有一圈只亮一點點的光暈，色調略偏，只看色調會被連進主體、變成一塊塊不透明的紫色
cand = (rspread >= 0.06) & (np.linalg.norm(img - bg, axis=-1) > 0.12)
lab, n = ndimage.label(cand)
body = ndimage.binary_fill_holes(lab == (np.argmax(ndimage.sum(cand, lab, range(1, n + 1))) + 1))
# 主體以外：比背景暗的部分是陰影（轉成半透明黑色，疊回背景色上與原圖相同），其餘透明
alpha = np.ones((h, w), np.float32)
rgb = img.copy()
# 主體範圍內與背景同色調的像素（泡泡下方最暗的陰影）也當成陰影，否則會以原圖的深紫色不透明地留下來，
# 換成別的背景色時泡泡周圍會出現一圈參差的深紫色邊
# 陰影的 rspread 實測最高約 0.13（JPEG 雜訊加上陰影略偏色），泡泡、勾勾、吉祥物都在 2 以上；
# 吉祥物的深色描邊 rspread 有時也低，但亮度比例約 0.3，陰影最暗也有約 0.64，用 rmean 分開（否則描邊會透出背景色）
outside = ~body | ((rspread < 0.3) & (rmean > 0.5))
# 先模糊再算：背景的 JPEG 雜訊（略暗的小點）不模糊的話會變成一點一點的半透明黑色；陰影本身很柔和，模糊不影響
rsmooth = ndimage.gaussian_filter(rmean, 6)
alpha[outside] = np.clip(1 - rsmooth[outside], 0, 1)
alpha[outside & (rsmooth >= 0.985)] = 0
rgb[outside] = 0
ys, xs = np.nonzero(body)
cy, cx = (ys.min() + ys.max()) / 2, (xs.min() + xs.max()) / 2
maxdist = np.sqrt((ys - cy) ** 2 + (xs - cx) ** 2).max()
scale = (SAFE_DIAMETER / 2 * WORK * SAFE_MARGIN) / maxdist  # 原圖像素 → 工作畫布像素
print(f"背景色 #{''.join(f'{int(round(c * 255)):02X}' for c in bg)}；主體中心 ({cx:.0f}, {cy:.0f})、最遠 {maxdist:.0f}px；縮放 {scale:.3f}")

rgba = np.dstack([rgb, alpha])
src = Image.fromarray((rgba * 255).round().astype(np.uint8), "RGBA")
nw, nh = round(w * scale), round(h * scale)
src = src.resize((nw, nh), Image.LANCZOS)
# 以 paste 放到夠大的畫布再裁切（paste 允許主體超出畫布）
canvas = Image.new("RGBA", (max(WORK, nw) * 3, max(WORK, nh) * 3), (0, 0, 0, 0))
ox, oy = canvas.width // 2 - round(cx * scale), canvas.height // 2 - round(cy * scale)
canvas.paste(src, (ox, oy))
fg = canvas.crop((canvas.width // 2 - WORK // 2, canvas.height // 2 - WORK // 2, canvas.width // 2 + WORK // 2, canvas.height // 2 + WORK // 2))

# 單色剪影：主體不透明、勾勾（綠色）鏤空、吉祥物的深色線稿鏤空成線條
# 剪影只取泡泡本體（亮的白／灰面），不含主體範圍邊緣帶到的陰影；勾勾連同深色描邊一起鏤空
lum = img @ np.array([0.299, 0.587, 0.114], np.float32)
bubble = ndimage.binary_fill_holes(body & (lum > 0.45))
bubble = ndimage.binary_opening(bubble, iterations=3)
green = (img[..., 1] > img[..., 0] + 0.08) & (img[..., 1] > img[..., 2] + 0.08)
check = ndimage.binary_dilation(ndimage.binary_fill_holes(green), iterations=10)
# 線稿：泡泡範圍內接近黑色的描邊（勾勾以外），加粗一點，縮到桌面圖示大小時才看得到。
# 門檻要低：鳥嘴是咖啡色（亮度約 0.4），門檻太高會把鳥嘴的一部分當成線稿，嘴巴變成一團粗線和雜點。
# 加粗前先去掉零碎的小點（JPEG 雜訊），否則每個小點都會被放大成一顆
lines = bubble & (lum < 0.25) & ~check
lab, n = ndimage.label(lines)
sizes = ndimage.sum(lines, lab, range(1, n + 1))
lines = np.isin(lab, np.nonzero(sizes >= 60)[0] + 1)
lines = ndimage.binary_dilation(lines, iterations=3)
mono_a = (bubble & ~check & ~lines).astype(np.float32)
mono = Image.fromarray(np.dstack([np.full((h, w, 3), 255, np.uint8), (mono_a * 255).astype(np.uint8)]), "RGBA").resize((nw, nh), Image.LANCZOS)
canvas = Image.new("RGBA", canvas.size, (0, 0, 0, 0))
canvas.paste(mono, (ox, oy))
mono = canvas.crop((canvas.width // 2 - WORK // 2, canvas.height // 2 - WORK // 2, canvas.width // 2 + WORK // 2, canvas.height // 2 + WORK // 2))

# 輸出用的背景色：不沿用原圖的 #6430B5，改用使用者偏好的舊版紫色（2026-12-20 決定）。
# 前景的陰影是半透明黑色，換背景色也疊得自然；設成 None 就改回原圖取樣的顏色
BG_OUT = (0x82, 0x53, 0xCA)
bg_rgb = BG_OUT or tuple(int(round(c * 255)) for c in bg)
full = Image.new("RGBA", (WORK, WORK), bg_rgb + (255,))
full.alpha_composite(fg)
# 舊版圖示：取 adaptive 的可見範圍（中央 72dp），做成圓角方形／圓形
vis = round(WORK * 72 / 108)
legacy = full.crop(((WORK - vis) // 2, (WORK - vis) // 2, (WORK + vis) // 2, (WORK + vis) // 2))


def masked(im, shape):
	m = Image.new("L", im.size, 0)
	d = ImageDraw.Draw(m)
	if shape == "round":
		d.ellipse((0, 0, im.width - 1, im.height - 1), fill=255)
	else:
		d.rounded_rectangle((0, 0, im.width - 1, im.height - 1), radius=round(im.width * 0.18), fill=255)
	out = im.copy()
	out.putalpha(m)
	return out


WEB_ONLY = "--web-only" in sys.argv

# 網頁版（PWA）圖示：
# - icon-192／512.png：整張方形、背景色鋪滿（manifest 標成 any maskable；主體在 61% 的圓內，
#   比 maskable 要求的 80% 安全圓還小，各種遮罩都裁不到）
# - apple-touch-icon.png（180px）：iOS 會自己加圓角，所以也是整張方形
WEB = ROOT / "web/public"
WEB.mkdir(parents=True, exist_ok=True)
for size in (192, 512):
	full.resize((size, size), Image.LANCZOS).convert("RGB").save(WEB / f"icon-{size}.png", optimize=True)
full.resize((180, 180), Image.LANCZOS).convert("RGB").save(WEB / "apple-touch-icon.png", optimize=True)
print("網頁版圖示：web/public/icon-192.png、icon-512.png、apple-touch-icon.png")
if WEB_ONLY:
	sys.exit(0)

for name, f in DENSITIES.items():
	d = RES / f"mipmap-{name}"
	d.mkdir(parents=True, exist_ok=True)
	s108, s48 = round(108 * f), round(48 * f)
	fg.resize((s108, s108), Image.LANCZOS).save(d / "ic_launcher_foreground.png", optimize=True)
	mono.resize((s108, s108), Image.LANCZOS).save(d / "ic_launcher_monochrome.png", optimize=True)
	masked(legacy.resize((s48, s48), Image.LANCZOS), "square").save(d / "ic_launcher.png", optimize=True)
	masked(legacy.resize((s48, s48), Image.LANCZOS), "round").save(d / "ic_launcher_round.png", optimize=True)

(RES / "values/ic_launcher_background.xml").write_text(
	'<?xml version="1.0" encoding="utf-8"?>\n<resources>\n\t<!-- 由 tools/icon/make_icon.py 產生（BG_OUT） -->\n'
	f'\t<color name="ic_launcher_background">#FF{"".join(f"{c:02X}" for c in bg_rgb)}</color>\n</resources>\n', encoding="utf-8")
for kind in ("ic_launcher", "ic_launcher_round"):
	(RES / f"mipmap-anydpi-v26/{kind}.xml").write_text(
		'<?xml version="1.0" encoding="utf-8"?>\n<!-- 由 tools/icon/make_icon.py 產生 -->\n'
		'<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">\n'
		'\t<background android:drawable="@color/ic_launcher_background" />\n'
		'\t<foreground android:drawable="@mipmap/ic_launcher_foreground" />\n'
		'\t<monochrome android:drawable="@mipmap/ic_launcher_monochrome" />\n'
		'</adaptive-icon>\n', encoding="utf-8")
# 預覽（桌面實際顯示的中央 72dp）：圓形遮罩（最嚴格）、圓角方形、主題圖示
def visible(im):
	return im.crop(((WORK - vis) // 2, (WORK - vis) // 2, (WORK + vis) // 2, (WORK + vis) // 2))


prev = Image.new("RGBA", (vis * 3 + 80, vis), (255, 255, 255, 255))
prev.alpha_composite(masked(visible(full), "round"), (0, 0))
prev.alpha_composite(masked(visible(full), "square"), (vis + 40, 0))
th = Image.new("RGBA", (WORK, WORK), (210, 225, 255, 255))
tint = Image.new("RGBA", (WORK, WORK), (40, 60, 120, 255))
th.paste(tint, (0, 0), mono)
prev.alpha_composite(masked(visible(th), "round"), (2 * vis + 80, 0))
prev.convert("RGB").save(Path(__file__).with_name("preview.png"))
print("完成；預覽：tools/icon/preview.png")
