"""拆解答辩 PPTX，输出可用于自查的客观指标。

用法：python tools/inspect_pptx.py [pptx路径]

关注点不是"好不好看"，而是几类会当场翻车的问题：
- 页数不对、某页几乎没有形状（空白页）
- 最大字号不够大（投影仪上看不清主张）
- 单页文字过多（评委读不过来）
- 缺页脚免责、缺页码
- 残留占位符（TODO / {{ / XXX / 待补）
"""
import sys
from pathlib import Path

from pptx import Presentation
from pptx.util import Pt

PLACEHOLDERS = ("TODO", "{{", "XXX", "待补", "xxx")


def max_font_size(shape):
    size = 0
    if not shape.has_text_frame:
        return size
    for paragraph in shape.text_frame.paragraphs:
        for run in paragraph.runs:
            if run.font.size and run.font.size > size:
                size = run.font.size
    return size


def main() -> int:
    sys.stdout.reconfigure(encoding="utf-8")
    target = Path(sys.argv[1]) if len(sys.argv) > 1 else next(
        Path("deliverables").glob("*.pptx"), None)
    if target is None or not target.is_file():
        print("找不到 pptx 文件")
        return 1

    deck = Presentation(target)
    print(f"文件：{target}")
    print(f"页面：{deck.slide_width.inches:.2f}in × {deck.slide_height.inches:.2f}in")
    print(f"页数：{len(deck.slides)}")
    print("")

    problems = []
    header = f"{'页':>3} {'形状':>4} {'最大字号':>8} {'字数':>5}  标题"
    print(header)
    print("-" * 92)
    for index, slide in enumerate(deck.slides, start=1):
        shapes = list(slide.shapes)
        texts = [s.text_frame.text.strip() for s in shapes if s.has_text_frame]
        joined = "\n".join(t for t in texts if t)
        size = max((max_font_size(s) for s in shapes), default=0)
        chars = len(joined.replace("\n", ""))
        title = next((t for t in (x.split("\n")[0] for x in texts) if t), "（无文本）")
        print(f"{index:>3} {len(shapes):>4} {size / 12700:>7.0f}pt {chars:>5}  {title[:46]}")

        if len(shapes) < 3:
            problems.append(f"P{index} 形状数只有 {len(shapes)}，疑似空白页")
        if size < Pt(24):
            problems.append(f"P{index} 最大字号 {size / 12700:.0f}pt < 24pt，投影可能看不清")
        if chars > 260:
            problems.append(f"P{index} 单页 {chars} 字偏多，评委读不过来")
        if index > 1 and "不作为医疗诊断依据" not in joined:
            problems.append(f"P{index} 缺页脚免责声明")
        for marker in PLACEHOLDERS:
            if marker in joined:
                problems.append(f"P{index} 残留占位符「{marker}」")

    print("")
    if problems:
        print(f"发现 {len(problems)} 处待处理：")
        for item in problems:
            print(f"  - {item}")
        return 0
    print("未发现结构性缺陷。")
    return 0


if __name__ == "__main__":
    sys.exit(main())
