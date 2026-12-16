#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""启动器图标预览生成器。

从 Android 图标的矢量资源生成预览，输出：

    dist/icon-preview/icon-512.png      未加外轮廓裁切的桌面视图
    dist/icon-preview/启动器图标预览.png  一张对照图：完整画布 / 圆角方形 / Squircle / 圆形
                                        + 24~96px 小尺寸可读性 + 单色主题图标版

为什么要有这个脚本：矢量图标在小尺寸、被各家 launcher 裁成不同形状时最容易翻车，
改完 XML 跑一次就能肉眼确认；模拟器上装包看图标既慢又只能看到一种裁形。

依赖 Pillow 和 fonttools。用法：
    C:\\Users\\<你>\\AppData\\Local\\Programs\\Python\\Python312\\python.exe tools\\preview_launcher_icon.py

可额外传入输出目录。
"""
import os
import sys
from pathlib import Path
from xml.etree import ElementTree

from fontTools.pens.basePen import BasePen
from fontTools.svgLib.path import parse_path
from PIL import Image, ImageChops, ImageDraw, ImageFilter, ImageFont

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT_DIR = sys.argv[1] if len(sys.argv) > 1 else os.path.join(ROOT, "dist", "icon-preview")

R = 648          # 用高分辨率渲染后再缩小，保留边缘细节
U = 108.0        # 矢量画布尺寸
K = R / U        # 单位换算


def label_font(size=17):
    """中文字体，缺失就退回默认（默认字体画不了中文，会变方块）"""
    for path in (r"C:\Windows\Fonts\msyh.ttc", r"C:\Windows\Fonts\simhei.ttf",
                 "/System/Library/Fonts/PingFang.ttc"):
        if os.path.exists(path):
            try:
                return ImageFont.truetype(path, size)
            except OSError:
                pass
    return ImageFont.load_default()


def rgb(h):
    h = h.lstrip("#")
    return tuple(int(h[i:i + 2], 16) for i in (0, 2, 4))


def mix(c1, c2, t):
    return tuple(c1[i] + (c2[i] - c1[i]) * t for i in range(3))


def stops_at(t, stops):
    """stops = [(offset, color), ...]，线性插值取值"""
    t = 0.0 if t < 0 else (1.0 if t > 1 else t)
    for i in range(len(stops) - 1):
        o1, c1 = stops[i]
        o2, c2 = stops[i + 1]
        if t <= o2:
            span = o2 - o1
            k = 0.0 if span <= 0 else (t - o1) / span
            return mix(c1, c2, k)
    return stops[-1][1]


ANDROID = "{http://schemas.android.com/apk/res/android}"
DRAWABLES = Path(ROOT) / "app/src/main/res/drawable"


class PathMask(BasePen):
    def __init__(self, dx, dy, even_odd):
        super().__init__(None)
        self.mask = Image.new("L", (R, R))
        self.dx = dx
        self.dy = dy
        self.even_odd = even_odd

    def point(self, p):
        return ((p[0] + self.dx) * K, (p[1] + self.dy) * K)

    def _moveTo(self, p):
        self.outline = ImageDraw.Outline()
        self.outline.move(*self.point(p))

    def _lineTo(self, p):
        self.outline.line(*self.point(p))

    def _curveToOne(self, a, b, c):
        self.outline.curve(*self.point(a), *self.point(b), *self.point(c))

    def _closePath(self):
        self.outline.close()
        layer = Image.new("L", (R, R))
        ImageDraw.Draw(layer).shape(self.outline, fill=255)
        combine = ImageChops.difference if self.even_odd else ImageChops.lighter
        self.mask = combine(self.mask, layer)

    def _endPath(self):
        self._closePath()


def linear_gradient(gradient, dx, dy):
    x0 = (float(gradient.get(ANDROID + "startX")) + dx) * K
    y0 = (float(gradient.get(ANDROID + "startY")) + dy) * K
    vx = (float(gradient.get(ANDROID + "endX")) + dx) * K - x0
    vy = (float(gradient.get(ANDROID + "endY")) + dy) * K - y0
    norm = vx * vx + vy * vy
    stops = [(float(item.get(ANDROID + "offset")), rgb(item.get(ANDROID + "color")))
             for item in gradient.findall("item")]
    palette = [tuple(int(v) for v in stops_at(i / 1024, stops)) + (255,) for i in range(1025)]
    xs = [(x - x0) * vx / norm for x in range(R)]
    ys = [(y - y0) * vy / norm for y in range(R)]
    layer = Image.new("RGBA", (R, R))
    layer.putdata([palette[min(1024, max(0, round((x + y) * 1024)))] for y in ys for x in xs])
    return layer


def render_vector(name, color=None):
    root = ElementTree.parse(DRAWABLES / (name + ".xml")).getroot()
    image = Image.new("RGBA", (R, R))

    def draw(parent, dx=0, dy=0):
        for node in parent:
            if node.tag == "group":
                draw(node, dx + float(node.get(ANDROID + "translateX", 0)),
                     dy + float(node.get(ANDROID + "translateY", 0)))
                continue
            pen = PathMask(dx, dy, node.get(ANDROID + "fillType") == "evenOdd")
            parse_path(node.get(ANDROID + "pathData"), pen)
            gradient = node.find(".//gradient")
            if color is not None or gradient is None:
                layer = Image.new("RGBA", (R, R), color or rgb(node.get(ANDROID + "fillColor")))
            else:
                layer = linear_gradient(gradient, dx, dy)
            alpha = float(node.get(ANDROID + "fillAlpha", "1"))
            layer.putalpha(pen.mask.point(lambda v: round(v * alpha)))
            image.alpha_composite(layer)

    draw(root)
    return image


def adaptive_view(img):
    edge = round(18 * K)
    return img.crop((edge, edge, R - edge, R - edge)).resize((R, R), Image.LANCZOS)


def mask_rounded(radius_ratio):
    m = Image.new("L", (R, R), 0)
    ImageDraw.Draw(m).rounded_rectangle([(0, 0), (R - 1, R - 1)], radius=R * radius_ratio, fill=255)
    return m.filter(ImageFilter.GaussianBlur(R * 0.004))


def mask_circle():
    m = Image.new("L", (R, R), 0)
    ImageDraw.Draw(m).ellipse([(0, 0), (R - 1, R - 1)], fill=255)
    return m.filter(ImageFilter.GaussianBlur(R * 0.004))


def mask_squircle(n=4.0):
    """超椭圆，逼近 Android 的 squircle 裁形"""
    m = Image.new("L", (R, R), 0)
    px = m.load()
    c = (R - 1) / 2.0
    for y in range(R):
        ny = abs((y - c) / c)
        for x in range(R):
            nx = abs((x - c) / c)
            px[x, y] = 255 if nx ** n + ny ** n <= 1.0 else 0
    return m.filter(ImageFilter.GaussianBlur(R * 0.004))


def masked(icon, mask, size):
    m = mask.resize((size, size), Image.LANCZOS)
    i = icon.resize((size, size), Image.LANCZOS)
    out = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    out.paste(i, (0, 0), m)
    return out


def main():
    os.makedirs(OUT_DIR, exist_ok=True)
    canvas = render_vector("ic_launcher_background")
    canvas.alpha_composite(render_vector("ic_launcher_foreground"))
    icon = adaptive_view(canvas)

    icon.resize((512, 512), Image.LANCZOS).save(os.path.join(OUT_DIR, "icon-512.png"))

    mono = adaptive_view(render_vector("ic_launcher_monochrome", rgb("#1B2540")))

    page = rgb("#F4F6FB")
    card = (255, 255, 255)
    pad = 36
    big = 250
    gap = 28
    small_sizes = [24, 40, 56, 72, 96]
    row2_h = 150
    row3_h = big + 74

    w = pad * 2 + big * 4 + gap * 3
    h = pad + 34 + big + 26 + row2_h + 26 + row3_h + pad
    sheet = Image.new("RGB", (w, h), page)
    d = ImageDraw.Draw(sheet)
    font = label_font()

    masks = [
        ("完整画布", None),
        ("圆角方形", mask_rounded(0.22)),
        ("Squircle", mask_squircle()),
        ("圆形", mask_circle()),
    ]
    x = pad
    y = pad + 34
    for name, mk in masks:
        tile = Image.new("RGBA", (big, big), card + (255,))
        if mk is None:
            tile.alpha_composite(canvas.resize((big, big), Image.LANCZOS))
        else:
            tile.alpha_composite(masked(icon, mk, big))
        sheet.paste(tile.convert("RGB"), (x, y))
        d.text((x + 2, y - 24), name, fill=rgb("#5A6478"), font=font)
        x += big + gap

    # 小尺寸可读性
    y2 = pad + 34 + big + 26
    d.text((pad + 2, y2 - 24), "小尺寸可读性（Squircle 裁形）：24 / 40 / 56 / 72 / 96 px",
           fill=rgb("#5A6478"), font=font)
    panel = Image.new("RGB", (w - pad * 2, row2_h), card)
    ImageDraw.Draw(panel).rounded_rectangle([(0, 0), (w - pad * 2 - 1, row2_h - 1)],
                                            radius=18, fill=card)
    px = 26
    sq = mask_squircle()
    for s in small_sizes:
        t = masked(icon, sq, s)
        panel.paste(t.convert("RGB"), (px, (row2_h - s) // 2), t)
        px += s + 34
    sheet.paste(panel, (pad, y2))

    # 单色主题图标
    y3 = y2 + row2_h + 26
    d.text((pad + 2, y3 - 24), "单色主题图标（Android 13+ Themed Icons）",
           fill=rgb("#5A6478"), font=font)
    x = pad
    for name, mk in [("Squircle", mask_squircle()), ("圆形", mask_circle())]:
        tile = Image.new("RGBA", (big, big), card + (255,))
        tile.alpha_composite(masked(mono, mk, big))
        sheet.paste(tile.convert("RGB"), (x, y3))
        x += big + gap

    out = os.path.join(OUT_DIR, "启动器图标预览.png")
    sheet.save(out)
    print("已生成：")
    print("  " + os.path.join(OUT_DIR, "icon-512.png"))
    print("  " + out)


if __name__ == "__main__":
    main()
