"""核对说明、大纲与交付演示文稿中公开展示的数字。"""

import argparse
import re
import sys
import unicodedata

from pptx import Presentation

from build_pptx import DELIVERY, OUTLINE, ROOT


DEFAULT_TESTS = 215


def slide_text(path):
    return "\n".join(
        shape.text
        for slide in Presentation(path).slides
        for shape in slide.shapes
        if shape.has_text_frame
    )


def check(tests):
    checks = (
        ("条款数", r"(\d+)\s*条条款", "50"),
        ("评测用例数", r"(\d+)\s*条评测用例", "43"),
        ("自动化测试数", r"(\d+)\s*项自动化测试", str(tests)),
        ("业务 Agent 数", r"(\d+)\s*(?:个\s*)?业务\s*Agent", "5"),
        ("分级指数 G", r"\bG\s*[=≈]\s*(\d+(?:\.\d+)?)(?![\d.])(?!(?:\s*[×÷]))", "26.57"),
        ("算例等级", r"(?<![IVX])(III|II|IV|I)\s*级(?:高度危害|中度危害|轻度危害|相对无害)?", "IV"),
    )
    paths = [ROOT / "README.md", OUTLINE]
    presentations = sorted(DELIVERY.glob("*.pptx"))
    if not presentations:
        print("不通过 deliverables/*.pptx：期望至少 1 份答辩文稿，实际缺失", file=sys.stderr)
    paths.extend(presentations)
    passed = bool(presentations)
    for path in paths:
        relative = path.relative_to(ROOT)
        try:
            raw = slide_text(path) if path.suffix == ".pptx" else path.read_text(encoding="utf-8")
        except Exception as error:
            print(f"不通过 {relative}：期望可读，实际读取失败（{error}）", file=sys.stderr)
            passed = False
            continue
        text = unicodedata.normalize("NFKC", raw.replace("**", ""))
        results = []
        for label, pattern, expected in checks:
            # 等级取自算例结果上下文，排除输入中的劳动强度和公式阈值。
            scope = text
            if label == "算例等级":
                scope = "\n".join(re.findall(r"\bG\s*[=≈]\s*\d+(?:\.\d+)?[^\n]{0,24}(?:\n[^\n]+)?", text))
            actual = sorted(set(re.findall(pattern, scope, flags=re.IGNORECASE)))
            if actual != [expected]:
                print(f"不通过 {relative} {label}：期望 {expected}，实际 "
                      f"{'、'.join(actual) if actual else '缺失'}", file=sys.stderr)
                passed = False
            else:
                value = "Ⅳ" if label == "算例等级" else expected
                results.append(f"{label} {value}")
        if len(results) == len(checks):
            print(f"通过 {relative}：{'，'.join(results)}")
    return 0 if passed else 1


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--tests", type=int, default=DEFAULT_TESTS, help="期望的自动化测试数")
    args = parser.parse_args()
    return check(args.tests)


if __name__ == "__main__":
    sys.exit(main())
