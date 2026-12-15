# tools/render_preview.py v1.0.1 | author: Peter | copyright (c) 2026 Peter
# created: 2026-12-13T21:40+08:00
# updated: 2026-12-14T14:52:46+08:00
# desc: 无设备时渲染黑胶盘面/界面预览图，用于肉眼核对圆心与唱针位置；统一 AudioPlay 命名。
"""渲染 AudioPlay 界面预览（非真机截图）。

两种视图：
  --view stage   上半黑胶唱盘 + 下半控制栏（对应 activity_main.xml）
  --view needle  唱针抖动位移放大示意，用于核对「转动 -> 抖动」的耦合关系

绘制参数与代码保持一致：
  VinylView: TURN_SECONDS=3.2, WOBBLE_DEG=1.5, WOBBLE_PER_TURN=3,
             PIVOT_ANGLE_DEG=-40, PIVOT_DISTANCE_RATIO=1.30, ARM_LENGTH_RATIO=0.66
"""
import argparse
import math
import os

from PIL import Image, ImageDraw, ImageFont

SCALE = 3
W_DP, H_DP = 412, 915

STAGE_BG = (22, 23, 26)
BAR_BG = (35, 36, 40)
ACCENT = (255, 45, 45)
TEXT_PRIMARY = (255, 255, 255)
TEXT_SECONDARY = (179, 179, 179)
DISC_DARK = (11, 11, 12)
DISC_MID = (28, 28, 30)
GROOVE = (60, 60, 64)
ARM = (188, 192, 200)
HEAD = (86, 91, 102)

FONT = "/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc"
FONT_BOLD = "/usr/share/fonts/opentype/noto/NotoSansCJK-Bold.ttc"

WOBBLE_DEG = 1.5
WOBBLE_PER_TURN = 3.0
PIVOT_ANGLE_DEG = -40.0
PIVOT_DISTANCE_RATIO = 1.30
ARM_LENGTH_RATIO = 0.66
PIVOT_INNER_FRACTION = 0.78
MARGIN_DP = 14
PIVOT_BASE_DP = 20
LABEL_RATIO = 0.30

DISC_INNER = (38, 39, 44)
DISC_MID = (20, 21, 25)
DISC_EDGE = (10, 11, 13)
DISC_RIM = (67, 69, 75)
LABEL_TOP = (237, 230, 216)
LABEL_MID = (227, 218, 200)
LABEL_BAND = (62, 38, 12)
LABEL_BOTTOM = (207, 196, 174)


def turntable_layout(w, h, dp=1.0):
    """与 VinylView.layoutTurntable 一致：盘心严格居中，唱臂角由几何反解。"""
    m = MARGIN_DP * dp
    base = PIVOT_BASE_DP * dp
    half_w, half_h = w / 2 - m, h / 2 - m
    a = math.radians(PIVOT_ANGLE_DEG)
    dx, dy = math.cos(a), math.sin(a)
    cands = [half_w, (half_h - base) / -dy, ((half_w - base) / dx) * PIVOT_INNER_FRACTION]
    r = min(cands)
    cx, cy = w / 2.0, h / 2.0
    px = cx + r * PIVOT_DISTANCE_RATIO * dx
    py = cy + r * PIVOT_DISTANCE_RATIO * dy
    return r, cx, cy, px, py


def arm_rest_angle(cx, cy, px, py):
    """转轴->盘心的真实角度，与 Kotlin 里的 armAngle 同源。"""
    return math.degrees(math.atan2(cy - py, cx - px))


def font(size_sp, bold=False):
    return ImageFont.truetype(FONT_BOLD if bold else FONT, int(size_sp * SCALE))


def tw(d, s, f):
    b = d.textbbox((0, 0), s, font=f)
    return b[2] - b[0]


def _sample(img, x, y):
    x = int(min(img.size[0] - 1, max(0, x)))
    y = int(min(img.size[1] - 1, max(0, y)))
    return img.convert("RGB").getpixel((x, y))


def blend_ellipse(img, cx, cy, r, color, alpha):
    """取样椭圆右端像素，按 alpha 与 color 混合。"""
    """按 alpha 把 color 合成到椭圆轮廓所在位置（PIL outline 本身不支持 alpha）。"""
    x = int(min(img.size[0] - 1, max(0, cx + r)))
    y = int(min(img.size[1] - 1, max(0, cy)))
    base = img.convert("RGB").getpixel((x, y))
    return tuple(int(base[i] * (1 - alpha) + color[i] * alpha) for i in range(3))


def _lerp(a, b, t):
    return tuple(int(a[i] + (b[i] - a[i]) * t) for i in range(3))


def draw_plinth(d, top, bottom, m=None):
    """唱机底板：极淡的圆角面板。"""
    if m is None:
        m = 4 * SCALE
    d.rounded_rectangle([m, top + m, W_DP * SCALE - m, bottom - m],
                        radius=22 * SCALE, outline=(46, 47, 52), width=1)


def draw_disc(d, cx, cy, radius, rotation_deg, marker=True, scale=SCALE, img=None):
    """静态盘面：盘体渐变 -> 音槽（外密内疏）-> 段落环 -> 红标贴（放射纹）。"""
    steps = max(48, int(radius))
    for i in range(steps, 0, -1):
        t = i / radius
        if t > 0.965:
            c = _lerp(DISC_EDGE, DISC_RIM, (t - 0.965) / 0.035)
        elif t > 0.55:
            c = _lerp(DISC_MID, DISC_EDGE, (t - 0.55) / 0.415)
        else:
            c = _lerp(DISC_INNER, DISC_MID, t / 0.55)
        d.ellipse([cx - i, cy - i, cx + i, cy + i], fill=c)

    # alpha 与 VinylView 对齐：GROOVE_LIGHT=0x2E(46) GROOVE_DARK=0x26(38) GROOVE_BAND=0x1A(26)
    inner_edge = radius * LABEL_RATIO + 1.5 * scale
    outer_edge = radius * 0.975
    ring, rr = 0, inner_edge
    while rr < outer_edge:
        t = (rr - inner_edge) / max(1e-6, outer_edge - inner_edge)
        emph = ring % 4 == 0
        col = blend_ellipse(img, cx, cy, rr,
                            (255, 255, 255) if emph else (0, 0, 0),
                            46 / 255 if emph else 38 / 255)
        d.ellipse([cx - rr, cy - rr, cx + rr, cy + rr], outline=col, width=1)
        rr += 3.6 * scale * (1 - 0.45 * t)
        ring += 1

    for f in (0.72, 0.58):
        d.ellipse([cx - radius * f, cy - radius * f, cx + radius * f, cy + radius * f],
                  outline=blend_ellipse(img, cx, cy, radius * f, (255, 255, 255), 26 / 255),
                  width=1)

    label_r = radius * LABEL_RATIO
    # 纸标：三段线性渐变（左上浅 -> 中 -> 下深），不做同心环
    for i in range(int(label_r) + 1):
        t = i / label_r
        c = _lerp(LABEL_TOP, LABEL_MID, t / 0.55) if t < 0.55 else _lerp(LABEL_MID, LABEL_BOTTOM, (t - 0.55) / 0.45)
        d.ellipse([cx - i, cy - i, cx + i, cy + i], fill=c)

    # 顶部厂牌弧带：非对称扇形，打破同心对称（眼睛感的解药）
    band_a0, band_a1 = -132 - 90, -48 - 90
    rr = label_r * 0.85
    d.arc([cx - rr, cy - rr, cx + rr, cy + rr], start=band_a0, end=band_a1,
          fill=_lerp(_sample(img, cx, cy), LABEL_BAND, 0.30), width=max(2, int(label_r * 0.30)))

    # 唯一一条横贯分割线（偏上）
    ink = _lerp(_sample(img, cx, cy), LABEL_BAND, 0.59)
    d.line([cx - label_r * .72, cy - label_r * .16, cx + label_r * .72, cy - label_r * .16],
           fill=ink, width=max(2, int(scale * 1.6)))

    # 文字位：右侧两组不等长短线（刻意不对称）
    d.line([cx - label_r * .30, cy + label_r * .30, cx + label_r * .46, cy + label_r * .30],
           fill=ink, width=max(2, int(scale * 2.4)))
    d.line([cx + label_r * .02, cy + label_r * .54, cx + label_r * .52, cy + label_r * .54],
           fill=ink, width=max(1, int(scale * 1.5)))

    # 外缘极细压印线（边界交代，非同心渐变）
    rr = label_r * 0.955
    d.ellipse([cx - rr, cy - rr, cx + rr, cy + rr],
              outline=_lerp(_sample(img, cx + rr, cy), LABEL_BAND, 0.27), width=1)

    if marker:
        # 定位窗：音槽区的一小段亮弧，旋转时最直观
        rr = radius * 0.90
        d.arc([cx - rr, cy - rr, cx + rr, cy + rr],
              start=rotation_deg - 90 - 4, end=rotation_deg - 90 + 4,
              fill=(238, 238, 240), width=max(2, int(scale * 3)))

    sp = max(1.5, radius * 0.014)
    d.ellipse([cx - sp, cy - sp, cx + sp, cy + sp], fill=(16, 17, 20))
    rr = sp * 1.9
    d.ellipse([cx - rr, cy - rr, cx + rr, cy + rr],
              outline=_lerp(_sample(img, cx + rr, cy), (255, 240, 214), 0.22), width=1)

def needle_angle(rotation_deg):
    return WOBBLE_DEG * math.sin(math.radians(rotation_deg * WOBBLE_PER_TURN))


def draw_arm(layer, center, disc_radius, rotation_deg, wobble_gain=1.0, pivot=None):
    """唱臂总成：底座柱 + 配重 + 锥形臂身 + 唱头壳 + 唱针（与 VinylView 对齐）。"""
    ld = ImageDraw.Draw(layer)

    if pivot is not None:
        pivot_x, pivot_y = pivot
    else:
        a = math.radians(PIVOT_ANGLE_DEG)
        pivot_x = center[0] + disc_radius * PIVOT_DISTANCE_RATIO * math.cos(a)
        pivot_y = center[1] + disc_radius * PIVOT_DISTANCE_RATIO * math.sin(a)

    # 静止角 = 转轴->盘心的真实角度（与 VinylView.armAngle 同源）
    rest = arm_rest_angle(center[0], center[1], pivot_x, pivot_y)
    angle = rest + needle_angle(rotation_deg) * wobble_gain
    rad = math.radians(angle)
    cos_a, sin_a = math.cos(rad), math.sin(rad)
    arm_len = disc_radius * ARM_LENGTH_RATIO

    def local(along, perp):
        return (pivot_x + along * cos_a - perp * sin_a,
                pivot_y + along * sin_a + perp * cos_a)

    s_ = SCALE
    tip = local(arm_len, 0)

    # 整体投影
    sh = local(arm_len * 0.55, 0)
    ld.line([pivot_x + 4 * s_, pivot_y + 5 * s_, sh[0] + 4 * s_, sh[1] + 5 * s_],
            fill=(0, 0, 0), width=int(9 * s_ / 2))

    # 配重块（臂尾反向）
    tail = local(-26 * s_, 0)
    ld.line([pivot_x, pivot_y, tail[0], tail[1]], fill=(75, 80, 90), width=int(17 * s_ / 2))

    # 臂身：暗底 + 亮面
    ld.line([pivot_x, pivot_y, tip[0], tip[1]], fill=(110, 116, 127), width=int(9 * s_ / 2))
    ld.line([pivot_x, pivot_y, tip[0], tip[1]], fill=ARM, width=int(5.5 * s_ / 2))

    # 唱头壳
    h_top, h_tip = arm_len - 2 * s_, arm_len + 16 * s_
    head = [local(h_top, -9 * s_), local(h_top, 9 * s_), local(h_tip, 3 * s_), local(h_tip, -3 * s_)]
    ld.polygon(head, fill=HEAD)
    e1, e2 = local(h_top, -9 * s_), local(h_tip, -3 * s_)
    ld.line([e1, e2], fill=(200, 205, 212), width=max(1, int(1.4 * s_)))

    # 唱针尖
    nd = local(h_tip + 4 * s_, 0)
    r = 2.2 * s_
    ld.ellipse([nd[0] - r, nd[1] - r, nd[0] + r, nd[1] + r], fill=(232, 236, 242))

    # 转轴座：底座盘 + 金属柱 + 螺钉
    b = 24 * s_
    ld.ellipse([pivot_x - b + 3 * s_, pivot_y - b + 4 * s_, pivot_x + b + 3 * s_, pivot_y + b + 4 * s_],
               fill=(0, 0, 0))
    base = 20 * s_
    for i in range(int(base), 0, -1):
        t = i / base
        c = (221, 226, 233) if t < 0.7 else (91, 96, 104)
        ld.ellipse([pivot_x - i, pivot_y - i, pivot_x + i, pivot_y + i], fill=c)
    ld.ellipse([pivot_x - base, pivot_y - base, pivot_x + base, pivot_y + base],
               outline=(60, 63, 70), width=max(1, int(1.2 * s_)))
    screw = 7 * s_
    ld.ellipse([pivot_x - screw, pivot_y - screw, pivot_x + screw, pivot_y + screw], fill=(235, 238, 242))


def icon(d, kind, cx, cy, size, fill):
    s = size / 2
    if kind == "play":
        d.polygon([(cx - s * 0.6, cy - s), (cx - s * 0.6, cy + s), (cx + s * 0.85, cy)], fill=fill)
    elif kind == "pause":
        w = s * 0.42
        d.rectangle([cx - s * 0.7, cy - s, cx - s * 0.7 + w, cy + s], fill=fill)
        d.rectangle([cx + s * 0.7 - w, cy - s, cx + s * 0.7, cy + s], fill=fill)
    elif kind in ("prev", "next"):
        sign = -1 if kind == "prev" else 1
        bar_x = cx + sign * s
        d.rectangle([bar_x - s * 0.22 - (0 if sign < 0 else 0), cy - s, bar_x + s * 0.22, cy + s], fill=fill)
        if kind == "prev":
            d.polygon([(cx - s * 0.35, cy), (cx + s * 0.6, cy - s), (cx + s * 0.6, cy + s)], fill=fill)
        else:
            d.polygon([(cx + s * 0.35, cy), (cx - s * 0.6, cy - s), (cx - s * 0.6, cy + s)], fill=fill)
    elif kind in ("repeat", "repeat_one"):
        w, h = s * 1.5, s * 0.95
        lw = max(2, int(SCALE * 1.6))
        d.arc([cx - w, cy - h, cx + w, cy + h * 0.35], 200, 20, fill=fill, width=lw)
        d.arc([cx - w, cy - h * 0.35, cx + w, cy + h], 20, 200, fill=fill, width=lw)
        d.polygon([(cx + w, cy - h * 0.15), (cx + w - s * 0.45, cy - h * 0.55),
                   (cx + w - s * 0.45, cy + h * 0.25)], fill=fill)
        if kind == "repeat_one":
            f1 = ImageFont.truetype(FONT_BOLD, max(8, int(size * 0.75)))
            d.text((cx - tw(d, "1", f1) / 2, cy - 6 * SCALE), "1", font=f1, fill=fill)


def render_stage(rotation_deg, playing, repeat_mode, out):
    img = Image.new("RGB", (W_DP * SCALE, H_DP * SCALE), STAGE_BG)
    d = ImageDraw.Draw(img)

    # 状态栏
    d.rectangle([0, 0, W_DP * SCALE, 24 * SCALE], fill=(30, 31, 35))
    f13 = font(13)
    d.text((12 * SCALE, 5 * SCALE), "12:30", font=f13, fill=TEXT_SECONDARY)
    d.text(((W_DP - 48) * SCALE, 5 * SCALE), "100%", font=f13, fill=TEXT_SECONDARY)

    bar_h = 236
    stage_top = 24 * SCALE
    stage_bottom = H_DP * SCALE - bar_h * SCALE

    # 上半：唱机（几何与 VinylView.layoutTurntable 一致）
    stage_h = stage_bottom - stage_top
    radius, cx, cy, pvx, pvy = turntable_layout(W_DP * SCALE, stage_h, SCALE)
    cy += stage_top                      # 舞台区为绝对坐标
    pvy += stage_top
    draw_plinth(d, stage_top, stage_bottom)
    draw_disc(d, cx, cy, radius, rotation_deg, img=img)

    layer = Image.new("RGBA", img.size, (0, 0, 0, 0))
    draw_arm(layer, (cx, cy), radius, rotation_deg, pivot=(pvx, pvy))
    img.paste(Image.alpha_composite(img.convert("RGBA"), layer).convert("RGB"), (0, 0))
    d = ImageDraw.Draw(img)

    # 下半：控制栏
    top = stage_bottom
    d.rectangle([0, top, W_DP * SCALE, H_DP * SCALE], fill=BAR_BG)
    x = 20 * SCALE
    right = (W_DP - 20) * SCALE
    y = top + 16 * SCALE

    f18b, f13 = font(18, True), font(13)
    d.text((x, y), "1/3 · C 大调上行琶音", font=f18b, fill=TEXT_PRIMARY)
    y += 26 * SCALE
    mode = {"off": "循环：关", "all": "列表循环", "one": "单曲循环"}[repeat_mode]
    d.text((x, y), f"00:03 / 00:06 · {mode}", font=f13, fill=TEXT_SECONDARY)
    y += 24 * SCALE

    # SeekBar
    mid = int((right - x) * 0.5)
    d.line([x, y + 6 * SCALE, right, y + 6 * SCALE], fill=(90, 90, 96), width=int(2.4 * SCALE))
    d.line([x, y + 6 * SCALE, x + mid, y + 6 * SCALE], fill=ACCENT, width=int(2.4 * SCALE))
    r = 7 * SCALE
    d.ellipse([x + mid - r, y + 6 * SCALE - r, x + mid + r, y + 6 * SCALE + r], fill=ACCENT)
    y += 30 * SCALE

    # 布局：左槽(循环) weight1 : 中槽(上一首/播放/下一首) wrap : 右槽占位 weight1
    cy_btn = y + 30 * SCALE
    mid_w = 56 * SCALE + 12 * SCALE + 76 * SCALE + 12 * SCALE + 56 * SCALE
    mid_left = (W_DP * SCALE - mid_w) / 2

    slot_left_center = (x + mid_left / 2)
    icon(d, "repeat_one" if repeat_mode == "one" else "repeat", slot_left_center, cy_btn,
         13 * SCALE, ACCENT if repeat_mode != "off" else TEXT_SECONDARY)

    prev_cx = mid_left + 28 * SCALE
    icon(d, "prev", prev_cx, cy_btn, 14 * SCALE, TEXT_PRIMARY)

    btn_r = 38 * SCALE
    bcx = mid_left + 56 * SCALE + 12 * SCALE + 38 * SCALE
    d.ellipse([bcx - btn_r, cy_btn - btn_r, bcx + btn_r, cy_btn + btn_r], fill=ACCENT)
    icon(d, "pause" if playing else "play", bcx, cy_btn, 16 * SCALE, (255, 255, 255))

    next_cx = mid_left + 56 * SCALE + 12 * SCALE + 76 * SCALE + 12 * SCALE + 28 * SCALE
    icon(d, "next", next_cx, cy_btn, 14 * SCALE, TEXT_PRIMARY)

    os.makedirs(os.path.dirname(out), exist_ok=True)
    img.save(out)
    print(f"{out} {img.size[0]}x{img.size[1]}")


def render_needle(out):
    """唱针抖动放大示意：三张等距小盘，把 1.6deg 抖动放大 8 倍显示。"""
    scale = 2
    radius, gap = 78 * scale, 46
    width = 3 * (2 * radius + gap) + gap
    height = 2 * radius + 200
    img = Image.new("RGB", (width, height), STAGE_BG)
    d = ImageDraw.Draw(img)
    f_title = ImageFont.truetype(FONT_BOLD, 17 * scale)
    f_note = ImageFont.truetype(FONT, 12 * scale)

    d.text((gap, 18), "唱针抖动位移（放大 8x 示意）", font=f_title, fill=TEXT_PRIMARY)

    for i, rot in enumerate((0.0, 30.0, 60.0)):
        cx = gap + radius + i * (2 * radius + gap)
        cy = 40 * scale + radius
        draw_disc(d, cx, cy, radius, rot, scale=scale, img=img)

        layer = Image.new("RGBA", img.size, (0, 0, 0, 0))
        saved, globals()["SCALE"] = SCALE, scale
        try:
            draw_arm(layer, (cx, cy), radius, rot, wobble_gain=8.0)
        finally:
            globals()["SCALE"] = saved
        img.paste(Image.alpha_composite(img.convert("RGBA"), layer).convert("RGB"), (0, 0))
        d = ImageDraw.Draw(img)

        a = needle_angle(rot)
        for line, color, dy in ((f"rotation {rot:.0f}\u00b0", TEXT_SECONDARY, 18),
                                (f"wobble {a:+.2f}\u00b0", ACCENT, 42)):
            d.text((cx - tw(d, line, f_note) / 2, cy + radius + dy), line, font=f_note, fill=color)

    d.text((gap, height - 34), "唱片停转 -> rotation 冻结 -> sin 项恒定 -> 唱针静止",
           font=f_note, fill=TEXT_SECONDARY)

    os.makedirs(os.path.dirname(out), exist_ok=True)
    img.save(out)
    print(f"{out} {img.size[0]}x{img.size[1]}")


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("--view", choices=["stage", "needle", "both"], default="both")
    a = ap.parse_args()
    if a.view in ("stage", "both"):
        render_stage(rotation_deg=24, playing=True, repeat_mode="all", out="docs/preview-ui.png")
        render_stage(rotation_deg=24, playing=False, repeat_mode="off", out="docs/preview-idle.png")
    if a.view in ("needle", "both"):
        render_needle(out="docs/preview-needle-wobble.png")
