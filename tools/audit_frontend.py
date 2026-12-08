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
ADDRESS = re.compile(r"""https?://[^\s"'<>]+|(?<=["'(=])\s*//[a-z0-9][^\s"'<>]*""", re.I)
ITEMS = (
    ("A 字号", "index.html、styles.css", "工人正文下限 18px，可读文字警告阈值 13px"),
    ("B 触控目标", "index.html、styles.css", "样式最小高宽各按 44px 校验"),
    ("C 对比度", "index.html、styles.css", "WCAG 相对亮度公式，普通文字 4.5:1，大字 3:1"),
    ("D 可访问性", "HTML、CSS、JS", "图片替代文字、标签、模式按键状态与动效偏好"),
    ("E 外部资源", "HTML、CSS、JS", "检查 HTTP、HTTPS 和协议相对地址"),
    ("F 禁用表述", "HTML、CSS、JS", "保留固定免责原句，扫描其余静态内容"),
)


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
        # 固定免责原句用于交代边界，其余位置仍逐字扫描。
        no_disclaimer = source
        if filename == "index.html":
            disclaimer = f'<span id="disclaimer-text">{DISCLAIMER}</span>'
            no_disclaimer = source.replace(disclaimer, " " * len(disclaimer), 1)
        for match in PROHIBITED.finditer(no_disclaimer):
            line = no_disclaimer.count("\n", 0, match.start()) + 1
            yield 2, "F 禁用表述", f"{filename}:{line}", f"发现「{match.group()}」"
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


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--browser", help="本机 Chromium 浏览器的可执行文件路径")
    args = parser.parse_args()
    files = {path: path.read_text(encoding="utf-8") for path in sorted(STATIC.rglob("*"))
             if path.suffix in {".html", ".css", ".js"} and path.is_file()}
    rows = list(source_checks(files))
    contexts = []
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
                        lowest = result["lowest"]
                        contrast = "无法判定" if lowest is None else f"{lowest:.2f}:1"
                        contexts.append(f"{context} 检查 {result['textCount']} 个文字目标、"
                                        f"{result['touchCount']} 个触控目标，最低可判定对比度 {contrast}")
                        for status, item, selector, detail in result["rows"]:
                            rows.append((status, item, f"index.html {selector}（{context}）", detail))
        except (OSError, ValueError, subprocess.SubprocessError) as error:
            rows.append((2, "A–C 样式检查", "静态首页", f"本机渲染未完成（{type(error).__name__}）"))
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
    REPORT.write_text("\n".join(lines) + "\n", encoding="utf-8")
    print(f"已生成 docs/frontend-audit.md。{summary}")
    return int(bool(counts[2]))


if __name__ == "__main__":
    raise SystemExit(main())
