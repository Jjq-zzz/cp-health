"""离线审查静态资源，用本机浏览器计算样式和 WCAG 对比度。"""

import argparse
import html
import json
import os
import re
import shutil
import subprocess
import tempfile
from html.parser import HTMLParser
from pathlib import Path
from urllib.parse import urlsplit

ROOT = Path(__file__).resolve().parents[1]
STATIC = ROOT / "cp-business/src/main/resources/static"
REPORT = ROOT / "docs/frontend-audit.md"
DISCLAIMER = "本系统基于大模型构建，所有结果仅供职业健康宣教参考，不作为医疗诊断依据。如需确诊，请前往正规职业病诊断机构。"
PROHIBITED = re.compile("百分比风险|诊断|确诊|排除|概率")
# 边界声明不是风险断言：「不做医学诊断」「不给诊断」「会被中止」都属于合规表述。
# 命中词前后出现这些线索词时放行，其余位置仍逐字报错。
REFUSAL = re.compile("不|拒绝|中止|禁止|免责|除外|范围外|不予|不含")
REFUSAL_CONTEXT = 45
ADDRESS = re.compile(r"""https?://[^\s"'<>]+|(?<=["'(=])\s*//[a-z0-9][^\s"'<>]*""", re.I)
ITEMS = (
    ("A 字号", "index.html、styles.css", "工人正文下限 18px，可读文字警告阈值 13px"),
    ("B 触控目标", "index.html、styles.css", "样式最小高宽各按 44px 校验"),
    ("C 对比度", "index.html、styles.css", "WCAG 相对亮度公式，普通文字 4.5:1，大字 3:1"),
    ("D 可访问性", "HTML、CSS、JS", "图片替代文字、标签、模式按键状态与动效偏好"),
    ("E 外部资源", "HTML、CSS、JS", "检查 HTTP、HTTPS 和协议相对地址"),
    ("F 禁用表述", "HTML、CSS、JS", "拦住诊断、确诊、概率类断言；放行拒绝语境的边界声明与固定免责原句"),
    ("G 字体基线", "styles.css、index.html", "标题字体不得含 Serif、Songti、STSong、Noto Serif"),
    ("H 计算样式基线", "evals/frontend-baseline.json", "默认模式刷新基线，--check 逐项对比并在差异时非零退出"),
)
BASELINE = ROOT / "evals/frontend-baseline.json"
STYLE_SELECTORS = (".site-header", ".site-header .brand-name", "#worker-title", ".lead", "#answer",
                   ".answer-lead", ".citation", ".citation-summary", "button.primary", "#message")
STYLE_PROPERTIES = ("fontFamily", "fontSize", "fontWeight", "color", "backgroundColor",
                    "letterSpacing", "lineHeight", "borderRadius")
TITLE_SELECTORS = (".site-header .brand-name", "#worker-title")
SERIF_TOKENS = ("serif", "songti", "stsong", "noto serif")


class Markup(HTMLParser):
    def __init__(self, source):
        super().__init__()
        self.nodes, self.labels = [], 0
        self.feed(source)

    def handle_starttag(self, tag, attrs):
        if tag == "label":
            self.labels += 1
        self.nodes.append((tag, dict(attrs), self.getpos()[0], self.labels > 0))

    def handle_endtag(self, tag):
        if tag == "label":
            self.labels = max(0, self.labels - 1)

    def handle_startendtag(self, tag, attrs):
        self.handle_starttag(tag, attrs)
        self.handle_endtag(tag)

    def issues(self, filename):
        ids = {a["id"] for _, a, _, _ in self.nodes if a.get("id")}
        labels = {a["for"] for tag, a, _, _ in self.nodes if tag == "label" and a.get("for")}
        for tag, attrs, line, wrapped in self.nodes:
            location = f"{filename}:{line}"
            if tag == "img" and "alt" not in attrs:
                yield 2, "D 可访问性", location, "图片缺少 alt"
            control = tag in {"select", "textarea"} or (tag == "input" and attrs.get("type") != "hidden")
            named = (wrapped or attrs.get("id") in labels or bool((attrs.get("aria-label") or "").strip())
                     or any(value in ids for value in (attrs.get("aria-labelledby") or "").split()))
            if control and not named:
                yield 2, "D 可访问性", location, f"{tag} 缺少可关联的标签"
            if "data-role-choice" in attrs and attrs.get("aria-pressed") not in {"true", "false"}:
                yield 2, "D 可访问性", location, "模式按键缺少有效的 aria-pressed"


def refusal_context(source, start, end):
    """取命中位置前后的上下文，用来判断这句是不是在明确拒绝某类请求。"""
    return source[max(0, start - REFUSAL_CONTEXT):min(len(source), end + REFUSAL_CONTEXT)]


def prohibited_hits(source):
    """先抹掉各处逐字复现的固定免责原句，再放行处于拒绝语境的边界声明。"""
    masked = source.replace(DISCLAIMER, " " * len(DISCLAIMER))
    for match in PROHIBITED.finditer(masked):
        if REFUSAL.search(refusal_context(masked, match.start(), match.end())):
            continue
        yield masked.count(chr(10), 0, match.start()) + 1, match.group()


def source_checks(files):
    for file, source in files.items():
        filename = file.relative_to(STATIC).as_posix()
        if file.suffix == ".html":
            yield from Markup(source).issues(filename)
        if file.suffix in {".css", ".js"}:
            motion = re.search(r"\b(?:animation|transition)(?:-[\w-]+)?\s*:\s*([^;}]+)", source)
            if motion and motion[1].strip() != "none" and not any(
                "prefers-reduced-motion" in content for content in files.values()
            ):
                yield 1, "D 可访问性", f"{filename}:{source.count(chr(10), 0, motion.start()) + 1}", "缺少减少动态效果设置"
        for line, term in prohibited_hits(source):
            yield 2, "F 禁用表述", f"{filename}:{line}", f"发现「{term}」"
        for match in ADDRESS.finditer(source):
            try:
                local = urlsplit(match.group().strip()).hostname in {"localhost", "127.0.0.1", "::1"}
            except ValueError:
                local = False
            if not local:
                yield 2, "E 外部资源", f"{filename}:{source.count(chr(10), 0, match.start()) + 1}", "存在外部地址"


def browser_path(explicit):
    if explicit:
        return Path(explicit)
    candidates = [shutil.which(name) for name in ("chrome", "chromium", "msedge")]
    for variable in ("ProgramFiles", "ProgramFiles(x86)", "LOCALAPPDATA"):
        if os.environ.get(variable):
            base = Path(os.environ[variable])
            candidates.extend([base / "Google/Chrome/Application/chrome.exe",
                               base / "Microsoft/Edge/Application/msedge.exe"])
    return next((Path(path) for path in candidates if path and Path(path).is_file()), None)


def measure(browser, index, css, script, directory, role, width):
    page = re.sub(r"<script\b[^>]*>.*?</script>|<link\b[^>]*>", "", index, flags=re.I | re.S)
    csp = """<meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'">"""
    page = page.replace("<head>", "<head>" + csp + "<style>" + css + "</style>", 1)
    page = page.replace('data-role="worker"', f'data-role="{role}"', 1)
    # Chromium 无头窗口有最小宽度限制，用同源内联框得到指定 CSS 视口。
    page = page.replace("</body>", "<script>" + script + """
        document.body.firstElementChild.id = "audit-result";
        parent.document.body.firstElementChild.replaceWith(
            parent.document.importNode(document.body.firstElementChild, true));
        </script></body>""", 1)
    wrapper = f'<meta charset="utf-8"><body><iframe width="{width}" height="850" srcdoc="{html.escape(page, quote=True)}"></iframe></body>'
    file = directory / f"{role}-{width}.html"
    file.write_text(wrapper, encoding="utf-8")
    result = subprocess.run([
        str(browser), "--headless", "--disable-gpu", "--disable-background-networking", "--no-first-run",
        f"--user-data-dir={directory / 'profile'}", "--host-resolver-rules=MAP * ~NOTFOUND",
        "--dump-dom", file.as_uri(),
    ], capture_output=True, encoding="utf-8", errors="replace", timeout=30, check=True)
    found = re.search(r'<pre id="audit-result">(.*?)</pre>', result.stdout, re.S)
    if not found:
        raise ValueError("浏览器没有返回审查结果")
    parsed = json.loads(html.unescape(found.group(1)))
    if parsed["width"] != width or not parsed["textCount"]:
        raise ValueError("页面的审查视口或样式结果无效")
    return parsed


def serif_token(family):
    """识别衬线字体名，先剔除通用族 sans-serif，避免把无衬线误判成衬线。"""
    lowered = family.lower().replace("sans-serif", "")
    return next((token for token in SERIF_TOKENS if token in lowered), None)


def font_rows(styles):
    """标题字体硬性断言：与基线差异无关，命中衬线即失败。"""
    for context in sorted(styles):
        for selector in TITLE_SELECTORS:
            record = styles[context].get(selector)
            if not record:
                yield 2, "G 字体基线", f"index.html {selector}（{context}）", "未取到该元素的计算样式"
                continue
            family = record.get("fontFamily", "")
            token = serif_token(family)
            if token:
                yield 2, "G 字体基线", f"index.html {selector}（{context}）", f"fontFamily 含衬线字体「{token}」：{family}"


def baseline_document(styles):
    return {context: {selector: styles[context].get(selector) for selector in STYLE_SELECTORS}
            for context in sorted(styles)}


def compare_baseline(previous, current):
    changes = []
    for context in sorted(set(previous) | set(current)):
        for selector in STYLE_SELECTORS:
            before = (previous.get(context) or {}).get(selector)
            after = (current.get(context) or {}).get(selector)
            if before is None or after is None:
                if before != after:
                    changes.append((context, selector, "整个元素",
                                    "存在" if before else "缺失", "存在" if after else "缺失"))
                continue
            for prop in STYLE_PROPERTIES:
                if before.get(prop) != after.get(prop):
                    changes.append((context, selector, prop, before.get(prop), after.get(prop)))
    return changes


def baseline_rows(styles, check):
    if not styles:
        state = "基线未比对" if check else "基线未更新"
        return [(2, "H 计算样式基线", "evals/frontend-baseline.json", f"未取得计算样式，{state}")]
    current = baseline_document(styles)
    if not check:
        BASELINE.parent.mkdir(parents=True, exist_ok=True)
        BASELINE.write_text(json.dumps(current, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        return [(0, "H 计算样式基线", "evals/frontend-baseline.json",
                 f"已更新基线：{len(current)} 个模式视口 × {len(STYLE_SELECTORS)} 个元素 × "
                 f"{len(STYLE_PROPERTIES)} 项计算样式")]
    if not BASELINE.is_file():
        return [(2, "H 计算样式基线", "evals/frontend-baseline.json", "基线文件不存在，先不带参数运行一次生成基线")]
    try:
        previous = json.loads(BASELINE.read_text(encoding="utf-8-sig"))
    except ValueError:
        return [(2, "H 计算样式基线", "evals/frontend-baseline.json", "基线文件不是有效 JSON")]
    changes = compare_baseline(previous, current)
    for context, selector, prop, before, after in changes:
        print(f"{context} / {selector} / {prop} / {before} → {after}")
    if changes:
        return [(2, "H 计算样式基线", "evals/frontend-baseline.json",
                 f"检测到 {len(changes)} 处计算样式变化，逐项见终端输出")]
    return [(0, "H 计算样式基线", "evals/frontend-baseline.json", "与基线一致，无计算样式变化")]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--browser", help="本机 Chromium 浏览器的可执行文件路径")
    parser.add_argument("--check", action="store_true", help="对比计算样式基线，有变化时以非零码退出")
    args = parser.parse_args()
    files = {path: path.read_text(encoding="utf-8") for path in sorted(STATIC.rglob("*"))
             if path.suffix in {".html", ".css", ".js"} and path.is_file()}
    rows = list(source_checks(files))
    contexts = []
    styles = {}
    browser = browser_path(args.browser)
    if not browser:
        rows.append((2, "A–C 样式检查", "静态首页", "未找到本机 Chrome、Edge 或 Chromium"))
    else:
        try:
            script = Path(__file__).with_suffix(".js").read_text(encoding="utf-8")
            with tempfile.TemporaryDirectory(prefix="cp-frontend-") as temporary:
                for role, mode in (("worker", "工人"), ("student", "学生")):
                    for width in (420, 1280):
                        context = f"{mode}模式 {width}px"
                        result = measure(browser, files[STATIC / "index.html"], files[STATIC / "styles.css"],
                                         script, Path(temporary), role, width)
                        styles[f"{role}-{width}"] = result.get("styles") or {}
                        lowest = result["lowest"]
                        contrast = "无法判定" if lowest is None else f"{lowest:.2f}:1"
                        contexts.append(f"{context} 检查 {result['textCount']} 个文字目标、"
                                        f"{result['touchCount']} 个触控目标，最低可判定对比度 {contrast}")
                        for status, item, selector, detail in result["rows"]:
                            rows.append((status, item, f"index.html {selector}（{context}）", detail))
        except (OSError, ValueError, subprocess.SubprocessError) as error:
            rows.append((2, "A–C 样式检查", "静态首页", f"本机渲染未完成（{type(error).__name__}）"))
    rows.extend(font_rows(styles))
    rows.extend(baseline_rows(styles, args.check))
    for item, location, detail in ITEMS:
        if not any(check == item or (item[0] in "ABC" and check.startswith("A–C")) for _, check, _, _ in rows):
            rows.append((0, item, location, detail))
    rows = sorted(set(rows), key=lambda row: (row[1], -row[0], row[2], row[3]))
    counts = [sum(status == rank for status, *_ in rows) for rank in range(3)]
    labels = ("通过", "警告", "失败")
    summary = f"通过 {counts[0]} 项，警告 {counts[1]} 项，失败 {counts[2]} 项。"
    lines = ["# 前端静态审查", "", summary, "",
             "本地浏览器计算静态页面样式，展开结构并填入必要样例。"
             "结果覆盖两种模式和两种视口。真机交互、动态状态及语音输出需人工验证。", ""]
    lines.extend(f"- {context}。" for context in contexts)
    lines.extend(["", "| 状态 | 检查项 | 位置 | 说明 |", "|---|---|---|---|"])
    for status, item, location, detail in rows:
        lines.append(f"| {labels[status]} | {item} | {location} | {detail} |")
        if status:
            print(f"{labels[status]} {item} {location} {detail}")
    lines.extend([
        "", "## 计算样式基线", "",
        "基线文件 `evals/frontend-baseline.json` 记录 10 个关键元素在两种模式、两种视口下的 8 项计算样式，"
        "结构为「模式-视口 → 选择器 → 属性 → 值」，按固定顺序输出，可直接 diff。", "",
        "- 更新基线：运行 `python tools/audit_frontend.py`，确认样式变化符合预期后再提交新基线。",
        "- 对比基线：运行 `python tools/audit_frontend.py --check`，逐项打印「元素 / 属性 / 旧值 → 新值」，"
        "有差异时以非零码退出，可直接接入提交前检查。",
        "- 标题字体是独立硬性断言：`.site-header .brand-name` 与 `#worker-title` 的 fontFamily 不得包含 "
        "Serif、Songti、STSong、Noto Serif，命中即判失败，与基线是否更新无关。",
        "- 基线绑定本机字体回退结果；更换机器或调整字体栈后，需要重新生成并逐项复核基线。", "",
    ])
    REPORT.write_text("\n".join(lines) + "\n", encoding="utf-8")
    print(f"已生成 docs/frontend-audit.md。{summary}")
    return int(bool(counts[2]))


if __name__ == "__main__":
    raise SystemExit(main())
