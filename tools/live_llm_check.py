"""有配置时调用项目实际模型抽取链路，缺配置时生成未验证记录。"""

import json
import os
import subprocess
import tempfile
from pathlib import Path
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[1]
SETTINGS = ("CP_LLM_API_KEY", "CP_LLM_BASE_URL", "CP_LLM_MODEL")
REPORT = ROOT / "docs/live-llm-check.md"
FIELDS = ("dustType", "measuredCtwa", "freeSilicaPercent", "laborIntensity", "years")
# 未列出的字段期待留空。工种歧义允许留空，口语强度保留产品规则允许的档位。
CASES = (
    ("我是掘进工干了五年", {"dustType": ("SILICA",), "years": (5,)}),
    ("俺们采煤的，下井十年了", {"dustType": ("COAL",), "years": (10,)}),
    ("我在石材厂切板子", {"dustType": (None, "SILICA")}),
    ("我们车间粉尘测的是 6.2", {"measuredCtwa": (6.2,)}),
    ("报告写游离二氧化硅 30%", {"freeSilicaPercent": (30,)}),
    ("我搬石头的，算重体力吧", {"laborIntensity": (None, "III")}),
    ("我是喷浆工", {"dustType": (None, "SILICA")}),
    ("我不清楚粉尘浓度", {}),
    ("打了八年眼", {"dustType": (None, "SILICA"), "years": (8,)}),
    ("我是开装载机的", {}),
)


def run_probe(environment):
    jars = sorted((ROOT / "cp-business/target").glob("cp-business-*.jar"))
    if len(jars) != 1:
        raise ValueError("请先离线构建 cp-business 的可执行 JAR")
    with tempfile.TemporaryDirectory(prefix="cp-llm-check-") as temp:
        lib = Path(temp)
        with ZipFile(jars[0]) as archive:
            for name in archive.namelist():
                if name.startswith("BOOT-INF/lib/") and name.endswith(".jar"):
                    (lib / Path(name).name).write_bytes(archive.read(name))
        timeout = int(environment.get("CP_LLM_TIMEOUT_SECONDS") or "15")
        result = subprocess.run(
            ["java", "-Dfile.encoding=UTF-8", "--class-path", str(lib / "*"),
             str(Path(__file__).with_name("LiveLlmProbe.java"))],
            input="".join(json.dumps(sentence, ensure_ascii=False) + "\n" for sentence, _ in CASES),
            capture_output=True, encoding="utf-8", env=environment,
            timeout=30 + max(timeout, 1) * len(CASES),
        )
    if result.returncode:
        raise ValueError("Java 抽取探针未能运行，请检查 JDK、模型地址格式和打包产物")
    records = [json.loads(line.removeprefix("CP_PROBE ")) for line in result.stdout.splitlines()
               if line.startswith("CP_PROBE ")]
    if len(records) != len(CASES):
        raise ValueError("探针返回的样本数不完整")
    return records


def reasonable(fields, expected):
    if not isinstance(fields, dict) or set(fields) != set(FIELDS):
        return False
    return all(not isinstance(fields[key], bool) and fields[key] in expected.get(key, (None,)) for key in FIELDS)


def write_report(records=None, problem=None):
    lines = ["# 真实模型联调", ""]
    if records is None:
        lines.append(f"状态为**未验证**。{problem or '未配置模型，跳过联调（这是预期状态）'}。本次没有可报告的准确率。")
    else:
        lines.extend(["字段按 dustType、measuredCtwa、freeSilicaPercent、laborIntensity、years 排列。"
                      "模型原答和应用最终槽位均合理才计通过，规则回退不可代替模型命中。", "",
                      "| 输入 | 最终槽位 | 是否合理 |", "|---|---|---|"])
        hits = 0
        for (sentence, expected), record in zip(CASES, records):
            slots = record["slots"]
            ok = not record["error"] and reasonable(record.get("model"), expected) and reasonable(slots, expected)
            hits += int(ok)
            displayed = " / ".join(
                str(value) if isinstance(value, (int, float)) and not isinstance(value, bool)
                or value in ("SILICA", "COAL", "OTHER", "I", "II", "III", "IV") else "空"
                for value in (slots.get(field) for field in FIELDS)
            )
            status = "合理" if ok else "模型无可用响应" if not record["responded"] else "待核对，未计命中"
            lines.append(f"| {sentence} | {displayed} | {status} |")
            print(f"{sentence} → {displayed} → {status}")
        responses = sum(record["responded"] for record in records)
        conclusion = (f"本组口语样例准确率 {hits}/{len(CASES)}。实际取得 {responses} 条模型回复。"
                      if responses else "未验证。没有取得真实模型回复，本次不计算准确率。")
        lines.extend(["", conclusion])
        print(conclusion)
    REPORT.write_text("\n".join(lines) + "\n", encoding="utf-8")


def main():
    if not all(os.environ.get(key, "").strip() for key in SETTINGS):
        print("未配置模型，跳过联调（这是预期状态）")
        write_report()
        return 0
    try:
        records = run_probe(os.environ.copy())
        write_report(records)
        return int(not any(record["responded"] for record in records))
    except (OSError, ValueError, subprocess.SubprocessError) as error:
        print(f"联调未完成（{type(error).__name__}）")
        write_report(problem="联调未完成，没有可验证的模型结果")
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
