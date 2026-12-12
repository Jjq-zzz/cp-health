# 交给 Trae 的修复提示词

> 用法：把下面「=== 提示词开始 ===」到「=== 提示词结束 ===」之间的全部内容，原样粘贴给 Trae（Cline/Trae Agent 模式），让它按步骤改代码并自测。

---

=== 提示词开始 ===

你是一名 Java 全栈工程师。请在现有项目 `基于多 Agent 的尘肺病职业健康预防系统` 中修复一个**会话状态粘滞导致答非所问**的 Bug。请严格遵守下面的根因分析、改动范围和验收标准，不要扩大改动面。

## 一、项目背景

- 多模块 Maven 工程，JDK 17；核心业务模块 `cp-business`，Agent 编排在 `cp-agent`，公共模型在 `cp-common`。
- 前端为原生静态页，位于 `cp-business/src/main/resources/static/`，功能台在 `platform/`。
- 聊天接口：`POST /api/chat`，返回 SSE（事件：meta / answer / envelope / done）。
- 会话状态由 `Session.pendingField` 驱动：当处于「追问某个缺失字段」状态时，下一条消息会被当作该字段的答案。

## 二、Bug 现象（已实测复现）

1. 用户先问一句岗位风险分级，例如「我是掘进工，干了五年，车间粉尘浓度实测 6.2，游离二氧化硅 30%」。
2. 系统进入追问状态，`session.pendingField = "laborIntensity"`（追问劳动强度）。
3. 此后用户在同一会话里输入「我想做培训考核」，系统仍返回 **岗位风险分级 Agent** 的追问，提示「这条暂时没识别出来」，继续问劳动强度——答非所问。
4. 实测：在 risk 待填状态下依次问 培训/自查/物料/群体/条款 五个模块，**5/5 全部被错判为 risk**。

## 三、根因（已定位，务必按此修）

文件：`cp-business/src/main/java/com/cp/business/chat/ChatService.java`

1. 方法 `advance(...)` 中，material、selfcheck、group 三种待填状态分支**都有 `switchTopic` 逃生阀**（检测到用户换话题就清掉待填状态、重新路由）。
2. 但处理普通 risk 待填字段的分支（`if (session.pendingField() != null) { ... }`，约 144–165 行）**没有这个逃生阀**：任何消息都被硬塞给 `field.fill(...)` 解析，解析失败就回「这条暂时没识别出来」并继续追问。
3. 现有的 `TOPIC_SWITCH` 正则只匹配疑问词（`什么是|怎么|为什么|如何|多久|哪些|吗|？|?`），**「我想做培训考核」不含这些词**，所以即便复用 `switchTopic` 也判不出来。
4. 结论：需要在 risk 待填分支里，新增「该消息是否是另一个模块的全新意图」的判定，命中就清空 `pendingField` 并重新路由。

## 四、改动要求

### 改动 1（核心，必须）：给 risk 待填分支补「换话题」逃生阀

仅修改 `ChatService.java`，**不要改动 `AgentOperations` 接口或任何跨模块方法签名**。

1）在 `ChatService` 类的常量区（`TOPIC_SWITCH` 附近）新增一个私有正则常量 `NEW_INTENT`，用于识别「明确的、属于其他 Agent 的强意图信号」。为保证切走后一定被正确的 Agent 接住，关键词必须与 `cp-agent/src/main/java/com/cp/agent/router/Router.java` 中 `RULES` 的强触发词保持一致，建议：

```java
/* 补字段期间，若用户明显提出了另一个模块的任务，视为换话题（与 Router.RULES 的强信号对齐） */
private static final Pattern NEW_INTENT = Pattern.compile(
        "培训|考试|考核|题库"                                   // TRAINING
        + "|自查|自测|自我检查"                                  // SELF_CHECK
        + "|短视频|脚本|海报|顺口溜|班前会|宣传文案|宣教材料|宣教物料|宣传物料|生成物料" // MATERIAL
        + "|(?:群体|人群).{0,6}(?:健康|风险|评估|分析|监测|报告)"  // GROUP_REPORT
        + "|(?:班组|车间|矿上|厂里|全厂|队里|工区|项目部).{0,6}\\d{1,6}\\s*(?:名|位)?\\s*(?:人|工人|员工|职工)"
        + "|鼻夹|面罩|防尘面具|防颗粒物|纱布口罩|医用外科|医用口罩|一次性口罩" // COMPLIANCE
        + "|什么是|科普|体检周期|检查周期|如何防护|怎么防护|如何预防|怎么预防|限值|容许浓度|标准值"); // EDU
```

2）将 risk 待填分支（`if (session.pendingField() != null) {` 内部）改为：**先判断能否作为该字段的答案；若不能、且消息命中 `NEW_INTENT`，则清空待填状态并重新路由**。改动后该分支开头如下（其余原有逻辑保持不变）：

```java
if (session.pendingField() != null) {
    var field = Arrays.stream(FollowUpField.values())
            .filter(item -> item.key.equals(session.pendingField()))
            .findFirst().orElseThrow();
    if (FollowUpField.isUnknown(message)) {
        var unknown = new HashSet<>(session.unknownFields());
        unknown.add(field.key);
        return evaluate(session, session.role(), session.collectedSlots(), unknown, true);
    }
    RiskSlots slots = field.fill(session.collectedSlots(), message);
    if (slots == null && NEW_INTENT.matcher(message == null ? "" : message).find()) {
        // 用户在补字段期间提出全新任务（如「我想做培训考核」）：清掉待填状态，按新消息重新路由
        Session reset = session.advance(session.role(), session.collectedSlots(), null,
                session.unknownFields(), session.lastIntent());
        return advance(reset, message, role);
    }
    if (slots == null) {
        // ……以下保持你原有的「重新描述工种则更新粉尘类型」逻辑不变……
    }
    return evaluate(session, session.role(), slots, session.unknownFields(), false);
}
```

约束与注意：
- 触发条件必须是 `slots == null`（即该消息确实**不是**当前字段的合法答案）**并且**命中 `NEW_INTENT`，两者同时成立才切走。这样保证正常作答（如「重体力」「搬石头」「6.2」「30%」「不清楚」）仍留在原流程。
- 保留原有「答非所问时若在重新描述工种则更新 dustType」的分支：像「我想挖煤几年」这种不含 `NEW_INTENT` 关键词、但含工种信息的消息，走原逻辑，不被误切。
- 递归调用 `advance(reset, ...)` 时 `reset.pendingField` 已为 null，会进入尾部正常路由，不会死循环。
- 不修改 `material` / `selfcheck` / `group` 三个已有分支。

### 改动 2（配套，建议）：功能台页面增加「清空会话」按钮

当前 `platform` 页无重置会话入口，用户一旦卡住只能等会话 30 分钟过期。

1）`cp-business/src/main/resources/static/platform/index.html`：在聊天区按钮行 `<div class="pf-chat__foot">` 内、「发送」按钮之前，加入：

```html
<button class="pf-link-btn" id="clearSession" type="button">清空会话</button>
```

2）`cp-business/src/main/resources/static/platform/platform.js` 的 `initChat()` 中，为 `#clearSession` 绑定点击：清除 `localStorage` 中 `SESSION_KEY`（值为 `"cp-session-platform"`）、清空 `#message`、隐藏 `#answer` 面板、把 `#chatStatus` 文案置为「已清空本机会话，下次提问将开启新会话。」。示例：

```javascript
var clear = byId("clearSession");
if (clear) {
    clear.addEventListener("click", function () {
        try { localStorage.removeItem(SESSION_KEY); } catch (error) { /* 忽略 */ }
        if (input) input.value = "";
        if (panel) { panel.hidden = true; panel.textContent = ""; }
        setStatus("已清空本机会话，下次提问将开启新会话。");
    });
}
```

3）在 `platform.css` 里补一个 `.pf-link-btn` 的轻量样式（次要按钮，与主按钮区分即可）。

### 不做的事

- 不改 `/api/chat`、`/api/archive` 等接口契约与返回结构。
- 不改 `Session`、`AgentOperations`、`Router`、`FollowUpField` 的公开方法签名。
- 不引入新依赖。

## 五、验收标准（必须自测通过）

### 1）编译与既有测试不回归

```bash
mvn -q -pl cp-business -am -DskipTests=false test
```

如耗时过长，至少保证 `mvn -q -pl cp-business -am compile` 通过，并单独跑 `ChatHttpTest`。

### 2）会话粘滞修复验证（启动服务后执行）

启动服务（端口以实际启动为准，下面脚本按 8090 写；如不同请替换）。

脚本逻辑：每个场景先在新会话里触发 risk 追问，再在同一会话追问各模块，断言返回的 `agent` 与期望一致。

```bash
python - <<'PY'
import json, urllib.request
BASE="http://localhost:8090"
def chat(msg, sid=None):
    d={"message":msg,"role":"worker"}
    if sid: d["sessionId"]=sid
    req=urllib.request.Request(BASE+"/api/chat", data=json.dumps(d).encode(),
        headers={"Content-Type":"application/json","Accept":"text/event-stream"})
    raw=urllib.request.urlopen(req, timeout=40).read().decode()
    env=None; meta=None
    for b in raw.strip().split("\n\n"):
        ln=dict(l.split(":",1) for l in b.split("\n") if ":" in l)
        if ln.get("event")=="envelope": env=json.loads(ln["data"])
        if ln.get("event")=="meta": meta=json.loads(ln["data"])
    return meta, env

cases=[("培训考核","我想做培训考核","training"),
       ("症状自查","我想做个症状自查","selfcheck"),
       ("宣教物料","帮我生成班前会防尘口罩宣教物料","material"),
       ("群体评估","我们班组60人做群体风险评估","group"),
       ("条款查询","什么是二级预防","edu")]
ok=0
for name,msg,expect in cases:
    m,e=chat("我是掘进工，干了五年，车间粉尘浓度实测 6.2，游离二氧化硅 30%")
    m2,e2=chat(msg, m["sessionId"])
    good=(e2["agent"]==expect)
    ok+=good
    print("%-8s 期望=%-9s 实际=%-9s %s"%(name,expect,e2["agent"],"PASS" if good else "FAIL"))
print("结果: %d/%d"%(ok,len(cases)))
PY
```

必须输出 `5/5`，全部 PASS。

### 3）正常作答不被误伤（回归）

- 在 risk 追问浓度时回「6.2」→ 继续往下问游离二氧化硅（`pendingField=freeSilicaPercent`）。
- 追问劳动强度时回「重体力」或「搬石头」→ 继续 risk 分级，不被切走。
- 追问时回「不清楚」→ 记录该项未知并跳过，不报错。

### 4）前端按钮

打开 `/platform/index.html`，在聊天区可见「清空会话」按钮；点击后输入框清空、回答区收起、状态提示更新；再次提问应开启新会话（响应 `meta.sessionId` 发生变化）。

## 六、交付说明（改完后请汇报）

- 列出实际修改的文件与关键 diff。
- 贴出上述 5/5 验证脚本输出与回归用例结果。
- 若某项无法通过，说明原因与下一步，不要谎报成功。

=== 提示词结束 ===
