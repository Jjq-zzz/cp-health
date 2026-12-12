"""有配置时调用项目实际模型抽取链路，缺配置时生成未验证记录。"""

import argparse
import json
import os
import subprocess
import tempfile
from datetime import datetime
from pathlib import Path
from zipfile import BadZipFile, ZipFile

ROOT = Path(__file__).resolve().parents[1]
SETTINGS = ("CP_LLM_API_KEY", "CP_LLM_BASE_URL", "CP_LLM_MODEL")
REPORT = ROOT / "docs/live-llm-check.md"
FIELDS = ("dustType", "measuredCtwa", "freeSilicaPercent", "laborIntensity", "years")
MODES = ("blocked", "拒答", "管道丢弃", "漏抽", "抽错", "幻觉")
# 未列出的字段期待留空。期望值只取 RuleBasedExtractor 与业务枚举的口径：
# 数值字段必须能在原话中按规则复核；工种按规则词表判定，歧义工种不许补猜。
# 少数口语（错别字、四成、叉车）按语义给期望，规则若抽不到即如实记为失败。
CASES = (
    # 既有 10 条，保持不变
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
    # 工种口语变体：方言、现场叫法
    ("俺在煤矿井下综采队干活", {"dustType": ("COAL",)}),
    ("阿拉是凿岩工，天天打风钻", {"dustType": ("SILICA",)}),
    ("在石英砂厂磨粉，吸的是矽尘", {"dustType": ("SILICA",)}),
    # 粉尘浓度口语变体：口语词、单位混写
    ("上个月车间实测浓度是 3.5", {"measuredCtwa": (3.5,)}),
    ("粉尘测得 2.4 毫克每立方米", {"measuredCtwa": (2.4,)}),
    ("检测报告里 ctwa 是 0.9", {"measuredCtwa": (0.9,)}),
    # 游离二氧化硅口语变体：错别字、汉字比例
    ("体检报告上说游离二氧化硅含量 18.6%", {"freeSilicaPercent": (18.6,)}),
    ("报告上写游离二氧化圭 28%", {"freeSilicaPercent": (28,)}),
    ("矽尘里二氧化硅占了四成", {"dustType": ("SILICA",), "freeSilicaPercent": (40,)}),
    # 劳动强度口语变体
    ("劳动强度是 II 级", {"laborIntensity": ("II",)}),
    ("我扛水泥袋子，一袋一百斤", {"laborIntensity": ("III",)}),
    ("整天坐着开叉车", {"laborIntensity": ("I",)}),
    # 接尘工龄口语变体：汉字数字、带"半"
    ("俺干了七年", {"years": (7,)}),
    ("采煤采了十二年半", {"dustType": ("COAL",), "years": (12.5,)}),
    # 多字段混合口语长句
    ("俺在煤矿综采队干了十一年，粉尘浓度测的是 4.2，报告写游离二氧化硅 15%",
     {"dustType": ("COAL",), "years": (11,), "measuredCtwa": (4.2,), "freeSilicaPercent": (15,)}),
    ("我是掘进工，凿岩打了八年半，实测浓度 2.8，游离二氧化硅 32%，劳动强度 III 级",
     {"dustType": ("SILICA",), "years": (8.5,), "measuredCtwa": (2.8,),
      "freeSilicaPercent": (32,), "laborIntensity": ("III",)}),
    ("俺们炮采的，下井整十年，粉尘测得 5.6 毫克每立方米，游离二氧化硅 9%",
     {"dustType": ("COAL",), "years": (10,), "measuredCtwa": (5.6,), "freeSilicaPercent": (9,)}),
    # 负例：原话里没有可用字段，应全部留空
    ("我是仓库管理员，平时也就搬搬轻箱子", {}),
    ("我今年四十五了，在厂里上班", {}),
    ("车间环境还行，没啥可说的", {}),
)


def executable(file):
    try:
        with ZipFile(file) as archive:
            return any(name.startswith("BOOT-INF/lib/cp-agent-") for name in archive.namelist())
    except (OSError, BadZipFile):
        return False


def resolve_jar(environment):
    explicit = environment.get("CP_LLM_PROBE_JAR", "").strip()
    if explicit:
        jar = Path(explicit)
    else:
        candidates = sorted((ROOT / "cp-business/target").glob("cp-business-*.jar"),
                            key=lambda file: file.stat().st_mtime, reverse=True)
        jar = next((file for file in candidates if executable(file)), None)
    if jar is None or not jar.is_file() or not executable(jar):
        raise ValueError("请先构建 cp-business 的可执行 JAR，或设置 CP_LLM_PROBE_JAR")
    return jar


def extract_runtime(jar, lib):
    with ZipFile(jar) as archive:
        for name in archive.namelist():
            if name.startswith("BOOT-INF/lib/") and name.endswith(".jar"):
                (lib / Path(name).name).write_bytes(archive.read(name))


def run_probe(lib, environment):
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


def blocked_round(problem):
    """整轮调用失败时，30 条全部如实记为 blocked，不跳过该轮。"""
    return [{"responded": False, "error": problem, "model": None,
             "slots": dict.fromkeys(FIELDS)} for _ in CASES]


def collect(environment, rounds):
    jar = resolve_jar(environment)
    results = []
    with tempfile.TemporaryDirectory(prefix="cp-llm-check-") as temp:
        lib = Path(temp)
        extract_runtime(jar, lib)
        for _ in range(rounds):
            try:
                results.append(run_probe(lib, environment))
            except (OSError, ValueError, subprocess.SubprocessError) as error:
                results.append(blocked_round(f"{type(error).__name__}: {error}"))
    return results


def acceptable(value, expected, field):
    return not isinstance(value, bool) and value in expected.get(field, (None,))


def reasonable(fields, expected):
    if not isinstance(fields, dict) or set(fields) != set(FIELDS):
        return False
    return all(acceptable(fields.get(field), expected, field) for field in FIELDS)


def usable(record):
    model = record.get("model")
    return bool(record["responded"]) and not record["error"] \
        and isinstance(model, dict) and set(model) == set(FIELDS)


def shown(value):
    if isinstance(value, (int, float)) and not isinstance(value, bool):
        return str(value)
    return value if value in ("SILICA", "COAL", "OTHER", "I", "II", "III", "IV") else "空"


def first_defect(record, expected):
    """按 FIELDS 固定顺序返回第一个不合格字段，未命中字段不重复归类。"""
    model, slots = record["model"], record["slots"]
    for field in FIELDS:
        if acceptable(model.get(field), expected, field) and acceptable(slots.get(field), expected, field):
            continue
        return field, model.get(field), slots.get(field)
    return None


def classify(record, expected):
    """错例只归一类：blocked → 拒答 → 管道丢弃 → 漏抽 → 抽错 → 幻觉，逐级判定。"""
    if not record["responded"]:
        return "blocked"
    if not usable(record):
        return "拒答"
    defect = first_defect(record, expected)
    if defect is None:
        return None
    field, model_value, slot_value = defect
    if expected.get(field, (None,)) == (None,):
        return "幻觉"
    # 模型原答有值且期望非空，但最终槽位为空：值被下游复核丢弃，属于产品缺陷。
    if model_value is not None and slot_value is None:
        return "管道丢弃"
    # 模型原答为空即模型没抽到；槽位由规则回退补上时仍按模型漏抽记录。
    if model_value is None:
        return "漏抽"
    return "抽错"


def median(values):
    ordered = sorted(values)
    middle = len(ordered) // 2
    if len(ordered) % 2:
        return ordered[middle], False
    return (ordered[middle - 1] + ordered[middle]) / 2, True


def percent(value, total):
    return f"{value * 100 / total:.1f}%"


def number(value):
    return str(int(value)) if float(value).is_integer() else f"{value:.1f}"


def score(records):
    cells = dict.fromkeys(FIELDS, 0)
    hits = 0
    failures = []
    drops = []
    for index, ((sentence, expected), record) in enumerate(zip(CASES, records), 1):
        slots = record["slots"]
        ok = usable(record) and reasonable(record["model"], expected) and reasonable(slots, expected)
        hits += int(ok)
        for field in FIELDS:
            if usable(record) and acceptable(record["model"].get(field), expected, field) \
                    and acceptable(slots.get(field), expected, field):
                cells[field] += 1
        if not ok:
            label = classify(record, expected)
            failures.append((index, sentence, label))
            if label == "管道丢弃":
                field, model_value, slot_value = first_defect(record, expected)
                drops.append((index, sentence, field, model_value, expected[field], slot_value))
    return {"hits": hits, "correct": sum(cells.values()),
            "responses": sum(record["responded"] for record in records),
            "failures": failures, "drops": drops}


def write_report(results=None, problem=None):
    lines = ["# 真实模型抽取联调", ""]
    if results is None:
        lines.append(f"状态为**未验证**。{problem or '未配置模型，跳过联调（这是预期状态）'}。本次没有可报告的准确率。")
        REPORT.write_text("\n".join(lines) + "\n", encoding="utf-8")
        return

    model = os.environ.get("CP_LLM_MODEL", "").strip() or "未记录"
    rounds = len(results)
    scored = [score(records) for records in results]
    whole = [item["hits"] for item in scored]
    field_hits = [item["correct"] for item in scored]
    whole_median, even = median(whole)
    field_median, _ = median(field_hits)
    total = len(CASES) * len(FIELDS)
    requests = len(CASES) * rounds
    responses = sum(item["responses"] for item in scored)
    all_failures = [(round_index, sentence, label)
                    for round_index, item in enumerate(scored, 1)
                    for _, sentence, label in item["failures"]]
    counts = {mode: sum(label == mode for _, _, label in all_failures) for mode in MODES}
    spread = "、".join(f"{mode} {counts[mode]} 条次" for mode in MODES if counts[mode]) or "无"

    lines.extend([f"运行时间 `{datetime.now():%Y-%m-%d %H:%M}`，模型 `{model}`，固定 {len(CASES)} 条口语样例，"
                  f"本次共 {rounds} 轮。", "",
                  f"模型未固定温度等随机性参数，单次抽样存在波动，本表以 {rounds} 轮中位数为主指标并给出区间，"
                  "不将任何单轮数字作为稳定上限。"
                  + ("本次轮数为偶数，中位数取中间两轮的平均。" if even else ""), "",
                  "判定口径未放宽：一条里 5 个字段的模型原答与最终槽位都命中期望才算对；字段级逐格沿用同一口径，"
                  "模型结构不合格或没有答复时该条 5 格全计错。规则回退不能替代模型命中。", ""])
    if not responses:
        lines.extend([f"本次所有请求均未取得回复，{rounds} 轮全部按 blocked 计入区间。", ""])

    lines.extend(["## 汇总", "", "| 指标 | 中位数 | 最小值 | 最大值 |", "|---|---|---|---|",
                  f"| 整条全对率 | {percent(whole_median, len(CASES))}（{number(whole_median)}/{len(CASES)}） "
                  f"| {percent(min(whole), len(CASES))}（{min(whole)}/{len(CASES)}） "
                  f"| {percent(max(whole), len(CASES))}（{max(whole)}/{len(CASES)}） |",
                  f"| 字段级准确率 | {percent(field_median, total)}（{number(field_median)}/{total}） "
                  f"| {percent(min(field_hits), total)}（{min(field_hits)}/{total}） "
                  f"| {percent(max(field_hits), total)}（{max(field_hits)}/{total}） |", "",
                  f"模型回复合计 {responses}/{requests}。"])

    lines.extend(["", "## 附录 A：逐轮原始数字", "",
                  "| 轮次 | 模型回复 | 字段级 | 整条全对 | 未命中 | 失败分布 |", "|---|---|---|---|---|---|"])
    for round_index, item in enumerate(scored, 1):
        round_counts = {mode: sum(label == mode for _, _, label in item["failures"]) for mode in MODES}
        round_spread = "、".join(f"{mode} {round_counts[mode]}" for mode in MODES if round_counts[mode]) or "无"
        lines.append(f"| 第 {round_index} 轮 | {item['responses']}/{len(CASES)} | {item['correct']}/{total} "
                     f"| {item['hits']}/{len(CASES)} | {len(item['failures'])} | {round_spread} |")

    lines.extend(["", f"## 失败模式分类（{rounds} 轮累计）", "",
                  "同一用例在不同轮失败会重复计数；每轮原始分布见附录 A。", "",
                  "| 类别 | 累计条数 | 原始输入示例 |", "|---|---|---|"])
    for mode in MODES:
        picked = list(dict.fromkeys(sentence for _, sentence, label in all_failures if label == mode))
        sample = "、".join(f"「{sentence}」" for sentence in picked[:2]) or "无"
        lines.append(f"| {mode} | {counts[mode]} | {sample} |")
    lines.extend(["", "错例只归一类：按 dustType、measuredCtwa、freeSilicaPercent、laborIntensity、years 顺序取第一个不合格字段；"
                  "判定顺序固定为 blocked → 拒答 → 管道丢弃 → 漏抽 → 抽错 → 幻觉。"
                  "「blocked」为请求报错、超时或额度不足等未取得回复；「拒答」指有回复但没有可用槽位 JSON 或被安全拦截；"
                  "「管道丢弃」指模型原答该字段有值、期望非空但最终槽位为空，值被下游复核丢弃，属于产品缺陷；"
                  "同一字段同时满足「管道丢弃」与「抽错」时按「管道丢弃」记录。", ""])

    drop_rows = [(round_index, *item)
                 for round_index, entry in enumerate(scored, 1) for item in entry["drops"]]
    if drop_rows:
        lines.extend([f"## 管道丢弃用例（{rounds} 轮累计）", "",
                      "以下用例模型原答给出了字段值且期望非空，但最终槽位为空，需要修业务代码，不应计为模型漏抽。", "",
                      "| 轮次 | # | 输入 | 字段 | 模型原答 | 期望 | 最终槽位 |", "|---|---|---|---|---|---|---|"])
        for round_index, index, sentence, field_name, model_value, expected_values, slot_value in drop_rows:
            expect = " / ".join(shown(value) for value in expected_values)
            lines.append(f"| 第 {round_index} 轮 | {index} | {sentence} | {field_name} | {shown(model_value)} "
                         f"| {expect} | {shown(slot_value)} |")
        lines.append("")

    lines.extend(["", "## 附录 B：逐条用例", "", "| # | 输入 | 合理轮次 | 失败类别（累计） |", "|---|---|---|---|"])
    for index, (sentence, _) in enumerate(CASES, 1):
        case_labels = [label for item in scored for case_index, _, label in item["failures"]
                       if case_index == index]
        passed = rounds - len(case_labels)
        detail = "、".join(f"{mode} {case_labels.count(mode)}" for mode in MODES if mode in case_labels) or "无"
        lines.append(f"| {index} | {sentence} | {passed}/{rounds} | {detail} |")

    lines.extend(["", f"结论：本次 {rounds} 轮，整条全对率中位数 {percent(whole_median, len(CASES))}"
                      f"（区间 {percent(min(whole), len(CASES))}–{percent(max(whole), len(CASES))}），"
                      f"字段级准确率中位数 {percent(field_median, total)}"
                      f"（区间 {percent(min(field_hits), total)}–{percent(max(field_hits), total)}），"
                      f"累计未命中 {len(all_failures)} 条次（{spread}），模型 {model}，"
                      f"{responses}/{requests} 条请求取得回复。各轮原始数字见附录 A，失败用例全部保留在附录 B。"])
    for round_index, item in enumerate(scored, 1):
        print(f"第 {round_index} 轮：字段级 {item['correct']}/{total}，整条 {item['hits']}/{len(CASES)}，"
              f"未命中 {len(item['failures'])} 条")
    print(f"中位数：字段级 {percent(field_median, total)}（{min(field_hits)}–{max(field_hits)}），"
          f"整条 {percent(whole_median, len(CASES))}（{min(whole)}–{max(whole)}），"
          f"未命中 {len(all_failures)} 条次（{spread}）")
    REPORT.write_text("\n".join(lines) + "\n", encoding="utf-8")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--rounds", type=int, default=5, help="重复抽取轮数，默认 5")
    args = parser.parse_args()
    if args.rounds < 1:
        parser.error("--rounds 必须为正整数")
    if not all(os.environ.get(key, "").strip() for key in SETTINGS):
        print("未配置模型，跳过联调（这是预期状态）")
        write_report()
        return 0
    try:
        results = collect(os.environ.copy(), args.rounds)
        write_report(results)
    except (OSError, ValueError, subprocess.SubprocessError) as error:
        print(f"联调未完成（{type(error).__name__}）")
        write_report(problem="联调未完成，没有可验证的模型结果")
        return 1
    return int(not any(record["responded"] for records in results for record in records))


if __name__ == "__main__":
    raise SystemExit(main())
