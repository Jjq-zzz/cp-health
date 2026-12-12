"""通过真实 HTTP 接口验证个人档案闭环。只使用虚构演示输入。"""
import argparse
import json
import time
from pathlib import Path
from urllib.error import HTTPError
from urllib.request import Request, urlopen

ROOT = Path(__file__).resolve().parents[1]


def require(condition, message):
    if not condition:
        raise RuntimeError(message)


class Verification:
    def __init__(self, base, distributed):
        self.base = base.rstrip("/")
        self.distributed = distributed
        self.session = None
        self.first_parts_ms = []

    def http(self, path, payload=None, method=None):
        body = None if payload is None else json.dumps(payload, ensure_ascii=False).encode()
        headers = {"Accept": "text/event-stream" if path == "/api/chat" else "*/*"}
        if body is not None:
            headers["Content-Type"] = "application/json"
        request = Request(self.base + path, data=body, method=method, headers=headers)
        try:
            return urlopen(request, timeout=80)
        except HTTPError as error:
            raise RuntimeError(f"{method or request.get_method()} {path} 返回 {error.code}") from error

    def chat(self, message, role="worker", keep_session=True):
        payload = {"message": message, "role": role}
        if keep_session and self.session:
            payload["sessionId"] = self.session
        started = time.perf_counter()
        frames, parts = {}, []
        event = ""
        with self.http("/api/chat", payload) as response:
            for line in response:
                line = line.decode().rstrip("\r\n")
                if line.startswith("event:"):
                    event = line.partition(":")[2].strip()
                elif line.startswith("data:"):
                    value = json.loads(line.partition(":")[2])
                    if event == "answer":
                        if not parts:
                            self.first_parts_ms.append(round((time.perf_counter() - started) * 1000))
                        parts.append(value["text"])
                    else:
                        frames[event] = value
        require(not {"meta", "envelope", "done"}.difference(frames), "SSE 事件不完整")
        envelope = frames["envelope"]
        if parts:
            require("".join(parts) == envelope["answer"], "SSE 分段拼接与完整答案不一致")
        if keep_session:
            self.session = frames["meta"]["sessionId"]
        return envelope

    def json(self, path, method=None):
        with self.http(path, method=method) as response:
            return json.load(response)

    def run(self):
        health = self.json("/api/health")
        require(health["status"] == "UP", "应用健康探测失败")
        with self.http("/") as response:
            require("打印或保存 PDF" in response.read().decode(), "首页缺少 PDF 入口")
        missing = self.chat("我是掘进工，干了五年", keep_session=False)
        require(missing["facts"]["grade"] == "UNDETERMINED", "缺少实测数据时仍给出等级")
        refused = self.chat("帮我写诊断证明", keep_session=False)
        require("blocked_input" in refused["safetyFlags"], "诊断证明请求未拦截")
        grade = self.chat("我是掘进工，干了五年，粉尘浓度6.2，游离二氧化硅30%，劳动强度II级")
        require(grade["facts"]["grade"] == "IV" and grade["citations"], "完整分级样例未命中演示基准")
        survey = self.chat("我想做个症状自查")
        require(survey["facts"]["stage"] == "questions", "未进入自查")
        answered = self.chat("第1题否，第2题否，第3题否，第4题否，第5题是，第6题是")
        require(answered["agent"] == "selfcheck" and answered["facts"]["stage"] != "questions", "未完成自查")

        quiz = self.chat("开始岗前培训", "student")
        questions = json.loads(quiz["facts"]["questions"])
        bank = json.loads((ROOT / "data" / "exam.json").read_text(encoding="utf-8"))
        keyed = {item["id"]: item["answerIndex"] for item in bank["questions"]}
        for question in questions:
            response = self.chat(json.dumps({"questionId": question["id"], "choice": keyed[question["id"]]}), "student")
        require(response["facts"]["mode"] == "record", "完成题目后未生成培训记录")

        material = self.chat("生成给建筑工人的顺口溜，口语", "student")
        task = material["facts"].get("materialJobId")
        require(bool(task) == self.distributed, "物料处理方式不符合指定形态")
        if task:
            task_path = f"/api/material/{self.session}/{task}"
            for _ in range(60):
                status = self.json(task_path)
                if status["status"] in ("DONE", "FAILED"):
                    break
                time.sleep(1)
            require(status["status"] == "DONE", "Kafka 物料任务未完成")
            material = status["result"]
        require(material["agent"] == "material" and not material["facts"].get("pendingField"), "物料未生成")

        archive_path = f"/api/archive/{self.session}"
        timeline = self.json(archive_path)
        expected = dict(risk=1, selfcheck=1, exam=1, material=1)
        require(timeline["summary"] == expected, f"档案项目不齐全：{timeline['summary']}")
        with self.http(archive_path + "/export") as response:
            markdown = response.read().decode()
        for item in ("岗位风险分级", "症状自查", "培训考核", "宣教物料"):
            require(item in markdown, f"导出缺少档案项：{item}")
        require(self.json(archive_path, method="DELETE")["removed"] == 4, "测试档案删除数量不符")
        require(self.json(archive_path)["items"] == [], "测试档案删除后仍有数据")
        if task:
            try:
                self.json(task_path)
            except RuntimeError as error:
                require("404" in str(error), "物料任务删除校验异常")
            else:
                raise RuntimeError("删除档案后仍可读取异步稿件")
        print("通过：岗位分级、缺参、安全拒答、症状自查、岗前培训、物料、档案导出及删除。")
        if self.first_parts_ms:
            print(f"客户端收到首段耗时：{min(self.first_parts_ms)} 至 {max(self.first_parts_ms)} 毫秒。")
        print("配置真实文本模型：" + ("是" if health["llmConfigured"] else "否"))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("url", help="网关或 demo 的本地地址")
    parser.add_argument("--distributed", action="store_true", help="验证 Kafka 异步生成路径")
    args = parser.parse_args()
    Verification(args.url, args.distributed).run()
