from PIL import Image, ImageDraw, ImageFont
from pathlib import Path


ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / "assets" / "architecture.png"
WIDTH, HEIGHT = 2000, 1180


def font(size: int, bold: bool = False) -> ImageFont.FreeTypeFont:
    candidates = [
        Path("C:/Windows/Fonts/msyhbd.ttc" if bold else "C:/Windows/Fonts/msyh.ttc"),
        Path("C:/Windows/Fonts/simhei.ttf"),
        Path("C:/Windows/Fonts/arial.ttf"),
    ]
    for item in candidates:
        if item.exists():
            return ImageFont.truetype(str(item), size)
    return ImageFont.load_default()


def rounded(draw, box, fill, outline=None, radius=24, width=3):
    draw.rounded_rectangle(box, radius=radius, fill=fill, outline=outline, width=width)


def centered_text(draw, box, text, fill, fnt, line_gap=8):
    lines = text.split("\n")
    heights = []
    widths = []
    for line in lines:
        bbox = draw.textbbox((0, 0), line, font=fnt)
        widths.append(bbox[2] - bbox[0])
        heights.append(bbox[3] - bbox[1])
    total_h = sum(heights) + line_gap * (len(lines) - 1)
    y = box[1] + ((box[3] - box[1]) - total_h) / 2
    for line, h, w in zip(lines, heights, widths):
        x = box[0] + ((box[2] - box[0]) - w) / 2
        draw.text((x, y), line, fill=fill, font=fnt)
        y += h + line_gap


def arrow(draw, start, end, color="#475569", width=5):
    draw.line([start, end], fill=color, width=width)
    x1, y1 = start
    x2, y2 = end
    if x2 >= x1:
        points = [(x2, y2), (x2 - 18, y2 - 10), (x2 - 18, y2 + 10)]
    else:
        points = [(x2, y2), (x2 + 18, y2 - 10), (x2 + 18, y2 + 10)]
    draw.polygon(points, fill=color)


def main():
    OUT.parent.mkdir(parents=True, exist_ok=True)
    img = Image.new("RGB", (WIDTH, HEIGHT), "#f8fafc")
    draw = ImageDraw.Draw(img)

    title_font = font(56, True)
    subtitle_font = font(26)
    section_font = font(31, True)
    body_font = font(25)
    small_font = font(22)
    badge_font = font(24, True)

    draw.text((90, 62), "Nova MiniFeed 架构总览", fill="#0f172a", font=title_font)
    draw.text(
        (94, 138),
        "成熟 Media3 播放核心 + 自研 Feed 调度、资源发现、缓存预加载、弱网策略与验收证据",
        fill="#475569",
        font=subtitle_font,
    )

    layer_boxes = [
        ((100, 230, 480, 400), "#dbeafe", "#2563eb", "交互层\nFeed UI", "RecyclerView / PagerSnapHelper\n点赞、评论、进度、倍速"),
        ((600, 230, 980, 400), "#dcfce7", "#16a34a", "调度层\n播放槽位", "PlayerSlotCoordinator\n单 active player"),
        ((1100, 230, 1480, 400), "#fae8ff", "#9333ea", "播放层\nMedia3 核心", "Media3MiniPlayer\nExoPlayer / PlayerView"),
        ((1600, 230, 1900, 400), "#ffedd5", "#ea580c", "数据层\nMP4 / HLS", "Media3SourceFactory\nCatalogRepository"),
    ]

    for box, fill, border, title, desc in layer_boxes:
        rounded(draw, box, fill=fill, outline=border)
        centered_text(draw, (box[0], box[1] + 12, box[2], box[1] + 82), title, "#0f172a", section_font)
        centered_text(draw, (box[0] + 24, box[1] + 88, box[2] - 24, box[3] - 18), desc, "#334155", small_font)

    for i in range(len(layer_boxes) - 1):
        arrow(draw, (layer_boxes[i][0][2] + 22, 315), (layer_boxes[i + 1][0][0] - 22, 315))

    mid_sections = [
        ((180, 535, 590, 785), "#ffffff", "#0ea5e9", "A6 预加载", ["next item 预热", "active ahead", "HLS segment warming", "同 URL 去重"]),
        ((710, 535, 1120, 785), "#ffffff", "#22c55e", "A7 / A8 缓存与边播", ["运行时 buffer", "SimpleCache + LRU", "CacheDataSource", "MP4/HLS 边下边播"]),
        ((1240, 535, 1650, 785), "#ffffff", "#f97316", "A10 弱网策略", ["BandwidthEstimator", "WeakNetworkPolicy", "低码率优先", "重试 Interceptor"]),
    ]

    for box, fill, border, title, items in mid_sections:
        rounded(draw, box, fill=fill, outline=border)
        draw.text((box[0] + 28, box[1] + 24), title, fill="#0f172a", font=section_font)
        y = box[1] + 78
        for item in items:
            draw.ellipse((box[0] + 30, y + 9, box[0] + 42, y + 21), fill=border)
            draw.text((box[0] + 58, y), item, fill="#334155", font=body_font)
            y += 44

    arrow(draw, (1300, 400), (1455, 535), color="#64748b", width=4)
    arrow(draw, (1300, 535), (1300, 400), color="#64748b", width=4)
    arrow(draw, (1230, 400), (915, 535), color="#64748b", width=4)
    arrow(draw, (905, 535), (1220, 400), color="#64748b", width=4)
    arrow(draw, (790, 400), (385, 535), color="#64748b", width=4)

    evidence_box = (160, 855, 1840, 1045)
    rounded(draw, evidence_box, fill="#eef2ff", outline="#4f46e5", radius=26)
    draw.text((205, 888), "验收证据链", fill="#312e81", font=section_font)
    evidence = [
        ((205, 945), "A1/A2/A4", "功能演示、截图、交互日志"),
        ((1000, 945), "A6/A7/A8", "预加载日志、cache hit/miss、cache span"),
        ((205, 995), "A9", "Perfetto trace、gfxinfo、200 次滑动"),
        ((1000, 995), "A10/A11", "弱网日志、后台释放与恢复日志"),
    ]
    for (x, y), badge, text in evidence:
        badge_w = 150 if len(badge) > 2 else 88
        rounded(draw, (x, y, x + badge_w, y + 44), fill="#4f46e5", outline=None, radius=14)
        centered_text(draw, (x, y, x + badge_w, y + 44), badge, "#ffffff", badge_font)
        draw.text((x + badge_w + 20, y + 8), text, fill="#334155", font=small_font)

    note = "说明：当前路线采用 Media3/ExoPlayer，提升稳定性，但不满足原题“禁用成熟播放器、自研 MediaCodec 内核”的硬约束。"
    draw.text((100, 1110), note, fill="#b45309", font=small_font)

    img.save(OUT)


if __name__ == "__main__":
    main()
