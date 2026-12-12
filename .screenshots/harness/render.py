"""离线渲染静态首页，生成改版前后的整页截图。

用法：python .screenshots/harness/render.py --prefix after [--only <scenario>]
页面来自 cp-business/src/main/resources/static，接口用本地桩数据替代，不联网。
无头 Chrome 的窗口宽度下限为 500px，因此统一把页面放进同源 iframe，
让 CSS 视口等于目标宽度，再按目标宽度裁剪截图。
"""

import argparse
import html
import json
import re
import subprocess
import tempfile
from pathlib import Path

from PIL import Image

ROOT = Path(__file__).resolve().parents[2]
STATIC = ROOT / "cp-business/src/main/resources/static"
OUT = ROOT / ".screenshots"
CHROME = Path(r"C:/Program Files/Google/Chrome/Application/chrome.exe")
MIN_WINDOW = 500

SESSION = "2f1c9f6a-3f6c-4a1e-9d1a-8b7c6d5e4f30"
DISCLAIMER = ("本系统基于大模型构建，所有结果仅供职业健康宣教参考，不作为医疗诊断依据。"
              "如需确诊，请前往正规职业病诊断机构。")

MOCK = """
<script>
(function () {
  var SESSION = "__SESSION__";
  var DISCLAIMER = "__DISCLAIMER__";
  var SCENARIO = "__SCENARIO__";
  try { localStorage.setItem("cp-session-worker", SESSION); localStorage.setItem("cp-session-student", SESSION);
        localStorage.setItem("cp-role", SCENARIO.indexOf("student") === 0 ? "student" : "worker"); } catch (e) {}
  function json(data) { return new Response(JSON.stringify(data), { headers: { "Content-Type": "application/json" } }); }
  function sse(events) {
    var text = events.map(function (item) { return "event: " + item[0] + "\\ndata: " + JSON.stringify(item[1]) + "\\n\\n"; }).join("");
    return new Response(text, { headers: { "Content-Type": "text/event-stream" } });
  }
  var answer = "你在井下掘进，接触的主要是矽尘。掘进工作面粉尘浓度高、分散度大，\\n\\n" +
    "1. 作业时坚持佩戴符合标准的防尘口罩，并按说明定期更换滤棉。\\n" +
    "2. 配合湿式作业与局部通风，减少粉尘扬起。\\n" +
    "3. 按规定参加上岗前、在岗期间和离岗时的职业健康检查。\\n\\n" +
    "目前缺少实测粉尘浓度和劳动强度数据，等级仅作参考。补充这两项后可以给出更贴近你岗位的判断。";
  var envelope = {
    agent: "risk", answer: answer,
    citations: [
      { std: "GBZ 2.1—2019", clause: "第 5.2 条", quote: "用人单位应当为劳动者配备符合国家职业卫生标准的个人防护用品，并指导其正确使用。" },
      { std: "GBZ 70—2015", clause: "附录 B", quote: "接触粉尘作业人员应当按规定进行上岗前、在岗期间和离岗时的职业健康检查。" }
    ],
    actions: [{ type: "open_selfcheck", label: "做个症状自查" }],
    riskLevel: "MEDIUM", disclaimer: DISCLAIMER, safetyFlags: ["no_diagnosis"],
    facts: { grade: "II", levelLabel: "中度风险", examInterval: "每年一次" }
  };
  var questions = [
    { id: "q1", text: "最近是否经常咳嗽，或早晨起来咳痰？" },
    { id: "q2", text: "活动后是否感到气短、喘不上气？" },
    { id: "q3", text: "是否有胸部发紧或隐痛的感觉？" }
  ];
  var selfcheck = {
    agent: "selfcheck", answer: "先回答几个问题，帮你梳理需要关注的情况。",
    citations: [], actions: [], riskLevel: "UNKNOWN", disclaimer: DISCLAIMER, safetyFlags: ["no_diagnosis"],
    facts: { stage: "questions", questions: JSON.stringify(questions) }
  };
  var edu = {
    agent: "edu",
    answer: "二级预防的重点是早期发现。\\n\\n1. 按周期参加职业健康检查，重点看胸片与肺功能。\\n" +
      "2. 出现持续咳嗽、咳痰或活动后气短，及时到职业病防治院就诊。\\n3. 岗位调换后仍需持续随访。",
    citations: [{ std: "GBZ 2.1—2019", clause: "第 4.4 条", quote: "用人单位应当组织从事接触职业病危害作业的劳动者进行上岗前、在岗期间和离岗时的职业健康检查。" }],
    actions: [], riskLevel: "UNKNOWN", disclaimer: DISCLAIMER, safetyFlags: ["no_diagnosis"],
    facts: { levelLabel: "二级预防" }
  };
  var timeline = {
    sessionId: SESSION,
    summary: { risk: 2, selfcheck: 1, exam: 1, material: 1 },
    items: [
      { type: "risk", title: "岗位风险 · 中度风险", detail: "掘进工 · 矽尘 · 接尘 5 年 · 建议每年一次职业健康检查", createdAt: "2026-12-08T09:12:00Z" },
      { type: "selfcheck", title: "症状自查 · 建议关注", detail: "3 题中 1 项为是，建议持续观察并按周期参加职业健康检查", createdAt: "2026-12-07T18:40:00Z" },
      { type: "exam", title: "培训考核 · 80 分", detail: "共 5 题，答对 4 题", createdAt: "2026-12-06T12:05:00Z" },
      { type: "material", title: "宣教物料 · 班前会", detail: "面向一线工人 · 严肃提醒语气", createdAt: "2026-12-05T08:30:00Z" }
    ]
  };
  window.fetch = function (url, options) {
    var u = String(url);
    if (u.indexOf("/api/health") === 0) return Promise.resolve(json({ status: "UP", llmConfigured: false, knowledgeChunks: 186, sessions: 4 }));
    if (u.indexOf("/api/archive/") === 0) {
      if (u.indexOf("/export") > 0) return Promise.resolve(new Response("# 档案", { headers: { "Content-Type": "text/markdown" } }));
      return Promise.resolve(json(timeline));
    }
    if (u.indexOf("/api/chat") === 0) {
      var body = JSON.parse((options && options.body) || "{}");
      var message = body.message || "";
      if (message.indexOf("自查") >= 0) {
        return Promise.resolve(sse([["meta", { sessionId: SESSION, intent: "SELF_CHECK", degraded: false }],
          ["envelope", selfcheck], ["done", { elapsedMs: 268 }]]));
      }
      if (message.indexOf("二级预防") >= 0 || message.indexOf("防护") >= 0 || message.indexOf("周期") >= 0) {
        return Promise.resolve(sse([["meta", { sessionId: SESSION, intent: "EDU", degraded: false }],
          ["envelope", edu], ["done", { elapsedMs: 356 }]]));
      }
      return Promise.resolve(sse([["meta", { sessionId: SESSION, intent: "RISK_ASSESS", degraded: false }],
        ["envelope", envelope], ["done", { elapsedMs: 412 }]]));
    }
    return Promise.resolve(new Response("{}", { status: 404 }));
  };
  window.addEventListener("load", function () {
    setTimeout(function () {
      var click = function (selector) { var node = document.querySelector(selector); if (node) node.click(); };
      if (SCENARIO === "worker-answer") click('[data-message="我是掘进工，干了五年"]');
      if (SCENARIO === "worker-selfcheck") click('[data-message="我想做个症状自查"]');
      if (SCENARIO === "student-answer") click('[data-tab="search"]') || click('#topic-examples button');
      if (SCENARIO === "student-levels") click('[data-tab="levels"]');
      if (SCENARIO === "student-material") click('[data-tab="material"]');
      if (SCENARIO === "student-training") click('[data-tab="training"]');
      if (SCENARIO === "worker-archive" || SCENARIO === "modal") click("#worker-archive");
      if (SCENARIO === "student-archive") click('[data-tab="archive"]');
      setTimeout(function () {
        if (SCENARIO === "modal") { var del = document.getElementById("archive-delete"); if (del && !del.disabled) del.click(); }
        setTimeout(function () {
          var footer = document.querySelector(".site-footer") || document.querySelector(".disclaimer");
          var bottom = footer ? footer.getBoundingClientRect().bottom + window.scrollY : document.documentElement.scrollHeight;
          var height = Math.ceil(bottom);
          var frame = parent.document.getElementById("frame");
          if (frame) frame.style.height = height + "px";
          var probe = parent.document.createElement("pre");
          probe.id = "probe";
          probe.style.display = "none";
          probe.textContent = height + "|" + innerWidth;
          parent.document.body.append(probe);
        }, 900);
      }, 700);
    }, 500);
  });
})();
</script>
"""

OVERRIDE = """
<style>
  html, body { height: auto !important; }
  body { display: block !important; }
  .work-area { overflow: visible !important; }
  .site-header { position: static !important; }
</style>
"""


def build(scenario, role):
    page = (STATIC / "index.html").read_text(encoding="utf-8")
    css = (STATIC / "styles.css").read_text(encoding="utf-8")
    js = (STATIC / "app.js").read_text(encoding="utf-8")
    page = re.sub(r'<link[^>]*rel="stylesheet"[^>]*>', "", page)
    page = re.sub(r'<script[^>]*src="[^"]*"[^>]*></script>', "", page)
    page = page.replace('data-role="worker"', f'data-role="{role}"', 1)
    mock = (MOCK.replace("__SESSION__", SESSION).replace("__DISCLAIMER__", DISCLAIMER)
            .replace("__SCENARIO__", scenario))
    page = page.replace("</head>", OVERRIDE + "<style>" + css + "</style>" + mock + "</head>", 1)
    page = page.replace("</body>", "<script>" + js + "</script></body>", 1)
    return page


def wrap(page, width):
    return ('<!doctype html><meta charset="utf-8">'
            '<style>html,body{margin:0;background:#fff}iframe{display:block;border:0}</style>'
            f'<iframe id="frame" width="{width}" height="900" srcdoc="{html.escape(page, quote=True)}"></iframe>')


def chrome(args, profile, timeout=60):
    return subprocess.run([str(CHROME), "--headless", "--disable-gpu", "--hide-scrollbars", "--no-first-run",
                           "--disable-background-networking", "--force-device-scale-factor=1",
                           f"--user-data-dir={profile}", *args],
                          capture_output=True, encoding="utf-8", errors="replace", timeout=timeout, check=True)


def render(scenario, role, width, prefix, directory):
    file = directory / f"{prefix}-{scenario}-{width}.html"
    file.write_text(wrap(build(scenario, role), width), encoding="utf-8")
    profile = directory / "profile"
    window = max(width, MIN_WINDOW)
    probe = chrome(["--virtual-time-budget=6000", f"--window-size={window},900", "--dump-dom", file.as_uri()], profile)
    found = re.search(r'<pre id="probe"[^>]*>(\d+)\|(\d+)</pre>', probe.stdout)
    height = min(int(found.group(1)) if found else 900, 4200)
    measured = int(found.group(2)) if found else 0
    target = OUT / prefix / f"{scenario}-{width}.png"
    target.parent.mkdir(parents=True, exist_ok=True)
    raw = directory / f"{prefix}-{scenario}-{width}-raw.png"
    chrome(["--virtual-time-budget=6000", f"--window-size={window},{height}",
            f"--screenshot={raw}", file.as_uri()], profile)
    with Image.open(raw) as image:
        image.crop((0, 0, width, min(height, image.height))).save(target)
    print(f"{target.relative_to(ROOT)}  {width}x{height}  视口 {measured}")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--prefix", default="after")
    parser.add_argument("--only", default="")
    args = parser.parse_args()
    scenarios = [("worker-home", "worker", 1440), ("worker-answer", "worker", 1440), ("worker-selfcheck", "worker", 1440),
                 ("worker-archive", "worker", 1440), ("modal", "worker", 1440), ("student-home", "student", 1440),
                 ("student-answer", "student", 1440), ("worker-home", "worker", 390), ("worker-answer", "worker", 390),
                 ("student-levels", "student", 1440), ("student-material", "student", 1440),
                 ("student-training", "student", 1440), ("student-levels", "student", 390),
                 ("student-material", "student", 390),
                 ("student-home", "student", 390), ("worker-home", "worker", 1024), ("worker-answer", "worker", 1024),
                 ("student-home", "student", 1024), ("worker-home", "worker", 1920), ("worker-answer", "worker", 1920),
                 ("student-home", "student", 1920)]
    with tempfile.TemporaryDirectory(prefix="cp-shots-") as temporary:
        directory = Path(temporary)
        for scenario, role, width in scenarios:
            if args.only and args.only not in scenario:
                continue
            render(scenario, role, width, args.prefix, directory)


if __name__ == "__main__":
    main()
