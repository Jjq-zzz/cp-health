"""把 data/params.json 里的粉尘限值与官方 PDF 原文逐项比对。

用法：python tools/verify_limits.py
退出码 0 表示全部一致；非 0 表示有出入（会打印明细）。

为什么要有这个脚本：粉尘 PC-TWA 是整个分级链路的数值基础。
它不是"大概对"就行——0.7 写成 2.5，风险等级会从 Ⅲ 级掉到 Ⅱ 级。
人工看一眼容易漏，机器比对不会。
"""
import json
import re
import sys
from pathlib import Path

from pypdf import PdfReader

PDF = Path("data/standards/_raw/GBZ2.1-2019.pdf")
PARAMS = Path("data/params.json")


def normalize(text: str) -> str:
    return re.sub(r"\s+", " ", text.replace("\u3000", " "))


def read_table_text() -> str:
    reader = PdfReader(PDF)
    pages = []
    for page in reader.pages:
        text = page.extract_text() or ""
        # 表2 跨 4 页：首页标题含"粉尘职业接触限值"，续页只写"表2 （续）"，
        # 因此只按"表2"筛选，不能按完整表名筛选。
        if "表2" in text and ("PC-TWA" in text or "总尘" in text):
            pages.append(normalize(text))
    if not pages:
        raise SystemExit("未找到粉尘职业接触限值表所在页面")
    return "\n".join(pages)


def expect(condition: bool, label: str, detail: str) -> list[str]:
    if condition:
        print(f"  [OK]   {label}")
        return []
    print(f"  [FAIL] {label}  -> {detail}")
    return [label]


def main() -> int:
    if not PDF.is_file():
        raise SystemExit(f"缺少原始 PDF：{PDF}（该目录被 .gitignore 排除，需重新下载）")
    params = json.loads(PARAMS.read_text(encoding="utf-8"))
    text = read_table_text()
    failures: list[str] = []

    silica = params["dustLimits"]["silicaDust"]
    total = silica["totalDustPcTwaMgPerM3"]
    resp = silica["respirableDustPcTwaMgPerM3"]

    print("矽尘（序号40）：")
    # 标准原文中该行为：10%≤M≤50% → 总尘 1、呼尘 0.7；50%<M≤80% → 0.7 / 0.3；>80% → 0.5 / 0.2
    silica_row = re.search(r"矽尘.{0,400}", text)
    failures += expect(silica_row is not None, "能定位到矽尘条目", "未匹配到「矽尘」")
    if silica_row:
        segment = silica_row.group(0)
        failures += expect(str(total["10to50"]) in segment and str(resp["10to50"]) in segment,
                           "10~50% 档：总尘 1 / 呼尘 0.7", segment[:120])
        failures += expect(str(total["50to80"]) in segment and str(resp["50to80"]) in segment,
                           "50~80% 档：总尘 0.7 / 呼尘 0.3", segment[:120])
        failures += expect(str(total["over80"]) in segment and str(resp["over80"]) in segment,
                           ">80% 档：总尘 0.5 / 呼尘 0.2", segment[:120])

    coal = params["dustLimits"]["coalDust"]
    print("煤尘（序号23）：")
    coal_row = re.search(r"煤尘（游离 SiO2含量＜10%）.{0,160}", text)
    failures += expect(coal_row is not None, "能定位到煤尘条目", "未匹配到「煤尘」")
    if coal_row:
        segment = coal_row.group(0)
        failures += expect(str(coal["totalDustPcTwaMgPerM3"]) in segment,
                           "总尘 4", segment[:120])
        failures += expect(str(coal["respirableDustPcTwaMgPerM3"]) in segment,
                           "呼尘 2.5", segment[:120])

    other = params["dustLimits"]["otherDust"]
    print("其他粉尘（序号49）：")
    other_row = re.search(r"其他粉尘.{0,120}", text)
    failures += expect(other_row is not None, "能定位到其他粉尘条目", "未匹配到「其他粉尘」")
    if other_row:
        failures += expect(str(other["totalDustPcTwaMgPerM3"]) in other_row.group(0),
                           "总尘 8", other_row.group(0)[:120])

    print("")
    if failures:
        print(f"比对失败 {len(failures)} 项：{failures}")
        return 1
    print("全部一致：params.json 的粉尘限值与官方 PDF 表2 逐项吻合。")
    return 0


if __name__ == "__main__":
    sys.exit(main())
