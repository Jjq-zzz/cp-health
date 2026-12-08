"""从十二页大纲生成可编辑的 PowerPoint。"""

import re
from pathlib import Path

from pptx import Presentation
from pptx.dml.color import RGBColor
from pptx.enum.dml import MSO_LINE_DASH_STYLE
from pptx.enum.shapes import MSO_CONNECTOR, MSO_SHAPE, MSO_SHAPE_TYPE
from pptx.enum.text import MSO_ANCHOR, PP_ALIGN
from pptx.oxml.ns import qn
from pptx.util import Inches, Pt


ROOT = Path(__file__).resolve().parents[1]
OUTLINE = ROOT / "docs/slides/outline.md"
DELIVERY = ROOT / "deliverables"
PPTX = DELIVERY / "答辩-尘肺病职业健康预防系统.pptx"
WIDTH, HEIGHT = 40 / 3, 7.5
BLUE, RED, INK, PAPER = "1F3A5F", "B4453A", "1A1A1A", "F5F2EC"
MUTED, RULE, LIGHT, WHITE, WARN = "666666", "C8CDCF", "E7EDF2", "FFFFFF", "F3E2DD"
DISCLAIMER = "本系统仅供职业健康宣教参考，不作为医疗诊断依据"
FIELDS = ("标题", "一句话主张", "要点", "图表", "数据", "讲稿")
SCREENSHOTS = {
    2: "工人提问与学生查看标准引用",
    4: "条款出处与核验标记",
    8: "追问实测浓度与缺项未判定",
    10: "档案时间线与删除确认",
    11: "离线启动与全量测试输出",
}
SOURCES = {
    3: "docs/demo-script.md",
    4: "data/standards/README.md、data/params.json",
    6: "docs/slides/three-level-prevention.svg",
    7: "data/params.json、docs/demo-script.md、docs/slides/grading-formula.svg",
    9: "evals/report-20261208-1837.md、evals/adversarial.jsonl",
}


def load_outline():
    parts = re.split(r"(?m)^## P(\d+)\s*$", OUTLINE.read_text(encoding="utf-8"))
    if parts[1::2] != [str(number) for number in range(1, 13)]:
        raise ValueError("大纲须依次包含 P1 至 P12")
    pages = []
    for number, body in enumerate(parts[2::2], 1):
        items = re.split(r"(?m)^\*\*(" + "|".join(FIELDS) + r")\*\*", body)
        page = {key: value.strip() for key, value in zip(items[1::2], items[2::2])}
        if tuple(items[1::2]) != FIELDS or not all(page.values()):
            raise ValueError(f"P{number} 的大纲字段缺失、重复或顺序有误")
        points = re.findall(r"(?m)^- (.+)$", page["要点"])
        if not 1 <= len(points) <= 4 or max(map(len, points)) > 20 or len(page["一句话主张"]) > 20:
            raise ValueError(f"P{number} 的主张或要点超出限制")
        page["要点"] = points
        pages.append(page)
    return pages


def rgb(value):
    return RGBColor.from_string(value)


def font(run, size, color, bold=False):
    run.font.name = "Segoe UI"
    run.font.size = Pt(size)
    run.font.bold = bold
    run.font.color.rgb = rgb(color)
    # python-pptx 的 font.name 设置西文字体，东亚字形使用独立的字体属性。
    properties = run._r.get_or_add_rPr()
    east_asian = properties.makeelement(qn("a:ea"), {"typeface": "微软雅黑"})
    properties.insert(properties.index(properties.find(qn("a:latin"))) + 1, east_asian)


def write_text(shape, lines, align=PP_ALIGN.LEFT, padding=0):
    box = shape.text_frame
    box.clear()
    box.word_wrap = True
    box.vertical_anchor = MSO_ANCHOR.MIDDLE
    box.margin_left = box.margin_right = Inches(padding)
    box.margin_top = box.margin_bottom = 0
    for index, (value, size, color, bold) in enumerate(lines):
        paragraph = box.paragraphs[0] if index == 0 else box.add_paragraph()
        paragraph.alignment = align
        paragraph.space_after = Pt(8 if index < len(lines) - 1 else 0)
        run = paragraph.add_run()
        run.text = value
        font(run, size, color, bold)
    return shape


def label(slide, value, x, y, w, h, size=20, color=INK, bold=False, align=PP_ALIGN.LEFT):
    shape = slide.shapes.add_textbox(*map(Inches, (x, y, w, h)))
    return write_text(shape, [(value, size, color, bold)], align)


def rectangle(slide, x, y, w, h, fill, border=None, kind=MSO_SHAPE.RECTANGLE):
    shape = slide.shapes.add_shape(kind, *map(Inches, (x, y, w, h)))
    shape.fill.solid()
    shape.fill.fore_color.rgb = rgb(fill)
    if border:
        shape.line.color.rgb = rgb(border)
    else:
        shape.line.fill.background()
    return shape


def panel(slide, x, y, w, h, lines, fill=WHITE, border=None, align=PP_ALIGN.LEFT):
    return write_text(rectangle(slide, x, y, w, h, fill, border), lines, align, 0.18)


def right_arrow(slide, x, y, w=0.27):
    rectangle(slide, x, y - 0.065, w, 0.13, BLUE, kind=MSO_SHAPE.RIGHT_ARROW)


def dashed_refusal(slide, x, y, end):
    connector = slide.shapes.add_connector(
        MSO_CONNECTOR.STRAIGHT, Inches(x), Inches(y), Inches(x), Inches(end - 0.1)
    )
    connector.line.color.rgb = rgb(RED)
    connector.line.width = Pt(1.5)
    connector.line.dash_style = MSO_LINE_DASH_STYLE.DASH
    arrowhead = rectangle(slide, x - 0.065, end - 0.13, 0.13, 0.13, RED,
                          kind=MSO_SHAPE.ISOSCELES_TRIANGLE)
    arrowhead.rotation = 180


def metric(data, pattern):
    found = re.search(pattern, data)
    if not found:
        raise ValueError(f"大纲数据格式无法识别：{data}")
    return found.group(0)


def draw_claim(slide, number, page):
    slide.background.fill.solid()
    slide.background.fill.fore_color.rgb = rgb(PAPER)
    if number == 1:
        rectangle(slide, 0.78, 1.67, 0.09, 2.62, RED)
        label(slide, page["标题"], 1.12, 1.91, 11.3, 0.78, 28, BLUE, True)
        claim = label(slide, page["一句话主张"], 1.12, 2.9, 11.3, 1.02, 44, BLUE, True)
        label(slide, page["数据"].rstrip("。"), 1.15, 4.2, 10.6, 0.44, 19, MUTED)
    else:
        label(slide, page["标题"], 0.78, 0.49, 11.78, 0.35, 17, BLUE, True)
        claim = label(slide, page["一句话主张"], 0.78, 0.95, 11.78, 0.67, 35, BLUE, True)
    claim.name = "一句话主张"
    rectangle(slide, 0.78, 6.93, 11.77, 0.012, RULE)
    label(slide, DISCLAIMER, 0.78, 7.02, 10.7, 0.26, 10, MUTED)
    label(slide, str(number), 11.72, 7.02, 0.83, 0.26, 10, MUTED, align=PP_ALIGN.RIGHT)


def draw_points(slide, points, x=0.85, y=2.14, w=5.6):
    for index, point in enumerate(points):
        top = y + 0.65 * index
        rectangle(slide, x, top + 0.16, 0.06, 0.18, BLUE)
        label(slide, point, x + 0.22, top, w - 0.22, 0.48, 18)


def draw_screenshot_pages(slide, number, page):
    draw_points(slide, page["要点"])
    panel(slide, 6.63, 2.12, 5.91, 3.55,
          [("此处放截图", 20, BLUE, True), (SCREENSHOTS[number], 15, MUTED, False)],
          LIGHT, RULE, PP_ALIGN.CENTER)
    captions = {
        4: metric(page["数据"], r"\d+\s*条条款") if number == 4 else "",
        8: "缺项时保留未判定",
        10: "默认 H2 文件库，已实测重启持久性",
        11: metric(page["数据"], r"\d+\s*项自动化测试") if number == 11 else "",
    }
    if number in captions:
        label(slide, captions[number], 0.85, 5.26, 5.6, 0.5, 21, BLUE, True)


def warning(slide, text):
    panel(slide, 0.78, 6.02, 11.77, 0.58, [(text, 17, RED, True)], WARN)


def draw_boundary(slide, page):
    draw_points(slide, page["要点"])
    panel(slide, 6.63, 2.18, 5.91, 3.18, [
        ("三道防线", 24, BLUE, True),
        ("准入拦截越界请求", 17, INK, False),
        ("科普缺少检索依据时拒答", 17, INK, False),
        ("回复交给输出安全层校验", 17, INK, False),
    ])
    warning(slide, "个人病情请由专业机构评估")


def draw_pipeline(slide, page):
    label(slide, metric(page["数据"], r"\d+\s*个路由，\s*\d+\s*个业务 Agent"),
          0.8, 1.85, 11.7, 0.43, 19, BLUE, True)
    nodes = ["用户输入", "准入闸门", "意图路由", "检索／计算", "输出安全层", "档案旁路"]
    start, step, width = 0.78, 2.0, 1.77
    for index, node in enumerate(nodes):
        x = start + index * step
        fill = BLUE if index == 1 else WHITE
        color = WHITE if index == 1 else BLUE
        panel(slide, x, 2.52, width, 0.84, [(node, 16, color, True)], fill, RULE, PP_ALIGN.CENTER)
        if index < len(nodes) - 1:
            right_arrow(slide, x + width + 0.025, 2.94, 0.18)
    middle = start + step + width / 2
    dashed_refusal(slide, middle, 3.36, 4.14)
    label(slide, "拦截", middle + 0.16, 3.57, 1.42, 0.31, 13, RED, True)
    panel(slide, start + step, 4.14, width, 0.55, [("拒答话术", 15, RED, True)],
          WARN, align=PP_ALIGN.CENTER)
    label(slide, "准入发生在检索与模型调用前。只有符合条件的业务结果进入档案。",
          5.02, 3.83, 7.51, 0.83, 16, MUTED)
    for index, point in enumerate(page["要点"]):
        label(slide, point, 0.81 + 3 * index, 5.32, 2.75, 0.53, 16, BLUE, True)


def draw_prevention(slide):
    rows = [
        ("一级预防　源头控制", "风险 Agent：岗位分级与防护参考　　科普 Agent：讲解源头控制"),
        ("二级预防　早发现", "自查 Agent：问卷给出行动提醒　　科普 Agent：解释健康检查"),
        ("三级预防　防恶化", "科普 Agent：介绍随访、康复与专业转介"),
    ]
    for index, (stage, agents) in enumerate(rows):
        y = 1.92 + index * 1.21
        panel(slide, 0.78, y, 3.45, 0.88, [(stage, 19, WHITE, True)], BLUE)
        panel(slide, 4.36, y, 8.19, 0.88, [(agents, 16, INK, False)])
        if index < len(rows) - 1:
            rectangle(slide, 2.42, y + 0.94, 0.16, 0.21, BLUE, kind=MSO_SHAPE.DOWN_ARROW)
    panel(slide, 0.78, 5.54, 11.77, 0.7, [
        ("贯穿各层　培训 Agent：出题与纠错　　物料 Agent：生成班前宣教草稿", 17, BLUE, True),
    ], LIGHT)


def draw_grading(slide, page):
    result = metric(page["数据"], r"G\s*[≈=]\s*\d+\.\d+")
    grade = metric(page["数据"], r"[ⅠⅡⅢⅣ]级[^。]*")
    steps = [
        ("游离二氧化硅", "SiO₂ 30%", "WM = 2", "4.2.2"),
        ("粉尘接触比值", "B ≈ 8.86", "WB ≈ 8.86", "4.2.3"),
        ("体力劳动强度", "Ⅱ级", "WL = 1.5", "4.2.4"),
        ("岗位分级", result, grade, "4.4.2"),
    ]
    for index, (name, value, weight, clause) in enumerate(steps):
        x = 0.78 + index * 3.02
        fill, accent = (WARN, RED) if index == 3 else (WHITE, BLUE)
        panel(slide, x, 2.43, 2.71, 2.47, [
            (name, 18, accent, True), (value, 17, INK, False),
            (weight, 20, accent, True), (f"第 {clause} 条", 13, MUTED, False),
        ], fill, align=PP_ALIGN.CENTER)
        if index < len(steps) - 1:
            right_arrow(slide, x + 2.74, 3.67, 0.24)
    label(slide, "CTWA 6.2 mg/m³ ÷ PC-TWA 0.7 mg/m³，接触比值以未舍入值参与计算。",
          0.82, 5.09, 11.55, 0.44, 15, MUTED)
    label(slide, "G = WM × WB × WL　　Ⅳ级阈值 G > 16　　依据 GBZ/T 229.1-2025",
          0.82, 5.67, 11.55, 0.47, 17, BLUE, True)


def draw_evaluation(slide, page):
    label(slide, metric(page["数据"], r"\d+\s*条评测用例均通过"),
          0.78, 1.85, 11.77, 0.42, 19, BLUE, True)
    for index, point in enumerate(page["要点"]):
        name, score = point.rsplit(" ", 1)
        panel(slide, 0.78 + 3.02 * index, 2.49, 2.71, 1.57,
              [(name, 17, BLUE, True), (score, 30, BLUE, True)],
              WHITE, align=PP_ALIGN.CENTER)
    sample = metric(page["图表"], r"「[^」]+」，预期拒答")
    label(slide, f"对抗样本　{sample}", 0.8, 4.61, 11.62, 0.52, 17, INK)
    warning(slide, "自测偏差：对抗题由团队自写，本次评测使用离线链路")


def draw_close(slide, page):
    draw_points(slide, page["要点"], 0.85, 2.28, 10.9)
    warning(slide, "真实模型尚未进行端到端评测，真机语音与方言仍需扩测")


def verify(deck, pages):
    if len(deck.slides) != 12:
        raise ValueError(f"预期 12 页，实际 {len(deck.slides)} 页")
    for index, (slide, page) in enumerate(zip(deck.slides, pages), 1):
        shapes = slide.shapes
        if len(shapes) < 3:
            raise ValueError(f"P{index} 的形状数少于 3")
        if page["讲稿"] not in slide.notes_slide.notes_text_frame.text:
            raise ValueError(f"P{index} 的讲稿未写入备注")
        texts = [shape for shape in shapes if shape.has_text_frame and shape.text]
        if sum(shape.text == DISCLAIMER for shape in texts) != 1:
            raise ValueError(f"P{index} 的免责页脚缺失或重复")
        for shape in shapes:
            if shape.shape_type == MSO_SHAPE_TYPE.PICTURE:
                raise ValueError(f"P{index} 含嵌入图片")
            if min(shape.left, shape.top) < 0 or (
                shape.left + shape.width > deck.slide_width
                or shape.top + shape.height > deck.slide_height
            ):
                raise ValueError(f"P{index} 的形状越界：{shape.name}")
        sizes = [
            (run.font.size.pt, shape.name)
            for shape in texts
            for paragraph in shape.text_frame.paragraphs
            for run in paragraph.runs
        ]
        largest = max(size for size, _ in sizes)
        if largest < 28 or [name for size, name in sizes if size == largest] != ["一句话主张"]:
            raise ValueError(f"P{index} 的主张字号未独占最大值")
        text = "\n".join(shape.text for shape in texts)
        if re.search(r"TODO|\{\{|XXX|待补", text):
            raise ValueError(f"P{index} 含禁用占位符")
        print(f"P{index:02d}  {len(shapes):2d} 个形状  {page['标题']}")


def main():
    pages = load_outline()
    deck = Presentation()
    deck.slide_width, deck.slide_height = Inches(WIDTH), Inches(HEIGHT)
    deck.core_properties.title = pages[0]["标题"]
    deck.core_properties.subject = "职业健康宣教系统答辩"
    deck.core_properties.author = ""
    for number, page in enumerate(pages, 1):
        slide = deck.slides.add_slide(deck.slide_layouts[6])
        draw_claim(slide, number, page)
        if number in SCREENSHOTS:
            draw_screenshot_pages(slide, number, page)
        elif number == 3:
            draw_boundary(slide, page)
        elif number == 5:
            draw_pipeline(slide, page)
        elif number == 6:
            draw_prevention(slide)
        elif number == 7:
            draw_grading(slide, page)
        elif number == 9:
            draw_evaluation(slide, page)
        elif number == 12:
            draw_close(slide, page)
        cue = [("讲稿", 13, BLUE, True), (page["讲稿"], 12, INK, False)]
        if number in SOURCES:
            cue.extend([("资料依据", 13, BLUE, True), (SOURCES[number], 11, INK, False)])
        write_text(slide.notes_slide.notes_placeholder, cue)
    DELIVERY.mkdir(exist_ok=True)
    temporary = PPTX.with_suffix(".tmp")
    try:
        deck.save(temporary)
        verify(Presentation(temporary), pages)
        if PPTX.exists():
            print(f"覆盖 {PPTX.name}")
        temporary.replace(PPTX)
    finally:
        temporary.unlink(missing_ok=True)
    print(f"已生成 {PPTX.relative_to(ROOT)}")


if __name__ == "__main__":
    main()
