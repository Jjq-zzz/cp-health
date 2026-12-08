"""向本机演示服务发送真实请求，并核验会话档案。"""

import argparse
import json
import re
import unicodedata
import urllib.error
import urllib.request
from urllib.parse import urlsplit


RISK = "我是掘进工，干了五年，粉尘浓度6.2，游离二氧化硅30%，劳动强度II级"
MATERIAL = "我要做个防尘口罩的短视频脚本，给建筑工人，口语一点"
SURVEY = "第1题否，第2题否，第3题否，第4题否，第5题否，第6题否"


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, request, fp, code, message, headers, newurl):
        return None


HTTP = urllib.request.build_opener(urllib.request.ProxyHandler({}), NoRedirect())


def get_json(url):
    with HTTP.open(url, timeout=20) as response:
        return json.load(response)


def chat(base, message, session=None, expected=None):
    payload = {"role": "worker", "message": message}
    if session:
        payload["sessionId"] = session
    request = urllib.request.Request(
        base + "/api/chat", json.dumps(payload, ensure_ascii=False).encode("utf-8"),
        {"Content-Type": "application/json; charset=utf-8", "Accept": "text/event-stream"},
    )
    with HTTP.open(request, timeout=30) as response:
        if response.headers.get_content_type() != "text/event-stream":
            raise ValueError("聊天接口未返回 SSE")
        stream = response.read().decode("utf-8")
    events = {}
    for block in re.split(r"\r?\n\r?\n", stream):
        event = next((line[6:].lstrip() for line in block.splitlines() if line.startswith("event:")), "")
        data = [line[5:].lstrip() for line in block.splitlines() if line.startswith("data:")]
        if event and data:
            events[event] = json.loads("\n".join(data))
    if "error" in events or not {"meta", "envelope", "done"} <= events.keys():
        raise ValueError("聊天未正常完成")
    returned = events["meta"].get("sessionId")
    if not returned or session and returned != session:
        raise ValueError("服务未返回一致的会话编号")
    result = events["envelope"]
    if result.get("agent") != expected or "blocked_input" in result.get("safetyFlags", []):
        raise ValueError(f"预期 {expected}，实际 {result.get('agent')}")
    return returned, result


def seed(base):
    health = get_json(base + "/api/health")
    if health.get("status") != "UP" or health.get("llmConfigured") is not False:
        raise ValueError("请使用已就绪且未启用模型的本机演示实例")
    session = None
    for _ in range(2):
        session, risk = chat(base, RISK, session, "risk")
        facts = risk.get("facts", {})
        grade = unicodedata.normalize("NFKC", str(facts.get("grade", "")))
        if abs(float(facts.get("g", -1)) - 26.57) >= 0.005 or grade != "IV":
            raise ValueError("分级算例没有得到 G≈26.57、Ⅳ级")
        chat(base, "我想做一次症状自查", session, "selfcheck")
        chat(base, SURVEY, session, "selfcheck")
        chat(base, MATERIAL, session, "material")
    url = base + "/api/archive/" + session
    timeline = get_json(url)
    counts = [timeline["summary"].get(kind, 0) for kind in ("risk", "selfcheck", "material")]
    if min(counts) < 2:
        raise ValueError(f"档案记录数不足 {counts}")
    print(f"sessionId {session}\n档案页链接（JSON 时间线） {url}")
    print(f"岗位风险 {counts[0]} 条，症状自查 {counts[1]} 条，宣教物料 {counts[2]} 条")
    print(f"分级算例 G≈{float(facts['g']):.2f}，Ⅳ级")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base-url", "-BaseUrl", default="http://localhost:8080", help="本机演示地址")
    args = parser.parse_args()
    base = args.base_url.rstrip("/")
    try:
        address = urlsplit(base)
        if (address.scheme != "http" or address.hostname not in {"localhost", "127.0.0.1", "::1"}
                or address.username or address.password or address.path or address.query or address.fragment):
            parser.error("地址必须为本机 HTTP 服务根地址")
        seed(base)
    except urllib.error.HTTPError as error:
        parser.exit(1, f"演示请求失败，HTTP {error.code}\n")
    except (OSError, ValueError, KeyError, TypeError) as error:
        parser.exit(1, f"演示失败：{error}\n")


if __name__ == "__main__":
    main()
