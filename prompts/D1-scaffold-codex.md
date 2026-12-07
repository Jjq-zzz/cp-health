# 交给 Codex 的提示词（D1 脚手架）

> 配套文档：[开发框架与里程碑.md](../开发框架与里程碑.md)
> 用法：复制 §3 的提示词块，粘进 Codex（CLI 用 `codex exec "$(cat prompts/D1-scaffold-codex.md)"` 或直接交互式粘贴）。

---

## 1. 三条使用原则

**① 一次只让 Codex 干一个可验收的阶段。**
"帮我做一个多 Agent 尘肺病系统" → 它必然给你一堆跑不起来的幻觉代码。
"D1 只做骨架 + 契约 + compose，`mvn package` 必须绿" → 它有明确的停止条件。

**② 验收命令必须写进提示词。**
Codex 最大的问题是"写完就当完成"。你要把 `mvn -q -DskipTests package`、`docker compose config` 这类**可执行的判定**写进去，它才会自己迭代到绿。

**③ 禁令要具体到词，不要写"注意安全"。**
写"禁止出现任何形式的诊断接口，禁止生成 `dx`/`diagnosis`/`确诊` 字段"才有效。

---

## 2. 通用提示词框架（后面每个阶段套这个）

```
【背景】   项目是什么、当前处在第几阶段、已完成什么
【目标】   本次只做哪几件事，明确"不做"什么
【契约】   必须遵守的类/接口/字段/目录，逐条列字段名和类型
【验收】   可直接执行的命令 + 期望结果
【禁令】   不允许的行为（幻觉数据、多余依赖、越界功能）
【报告】   结束时要输出什么（改了哪些文件、验收结果、遗留问题）
```

缺任何一段，Codex 都会自由发挥。**§3 就是按这六段写的。**

---

## 3. D1 提示词（复制以下整块给 Codex）

```text
你是资深 Java 后端工程师。请在我指定的目录中搭建一个项目的 D1 脚手架。

════════ 【背景】 ════════

项目名：基于多 Agent 的尘肺病职业健康预防系统
目录：  D:\1\Documents\基于多 Agent 的尘肺病职业健康预防系统
        ⚠️ 路径含中文与空格，见【禁令】第 6 条

项目定位：面向粉尘作业工人与公共卫生学生的职业健康"宣教"系统，
          严格不做医学诊断。能力按预防医学三级预防组织：
          一级（岗位风险识别/防护）、二级（科普/筛查指引）、三级（康复与随访指引）。
技术形态：Spring Boot 3 + Spring AI 的多 Agent 系统，
          主控路由 + 5 个业务 Agent（risk/edu/selfcheck/training/material）。

本次是第 1 天（D1），只搭骨架与契约。
已存在的文件：README.md、开发框架与里程碑.md（不要改这两个）。

════════ 【目标】 ════════

严格按以下 6 项交付，不做第 7 项：

1. Maven 多模块工程，父 POM + 6 个子模块，能编译：
   cp-common, cp-knowledge, cp-agent, cp-business, cp-gateway, (frontend 为静态目录，非 Maven 模块)
   父 POM 用 dependencyManagement 统一版本；JDK 17；字符集 UTF-8。

2. 在 cp-common 中实现 4 个类型，字段必须与我给的完全一致：
   - AgentEnvelope（Java record）
   - Intent（enum）
   - RiskLevel（enum）
   - Disclaimer（final 类，持有免责文案常量）

3. docker-compose.yml：MySQL 8 / Redis 7 / MongoDB 7 / Kafka(KRaft 单节点) 四个服务，
   全部用 named volumes，不 bind mount 到项目目录。

4. data/params.json：粉尘风险参数表的**空壳结构**（值用 "__TODO_VERIFY__" 占位，见禁令 3）。

5. .trae/rules/project.md：项目规则文件（技术栈、包名、目录、边界禁令、免责文案）。

6. 让下列命令全部成功：
   mvn -q -DskipTests package
   docker compose config

════════ 【契约】 ════════

基础包名统一为 com.cp（cp = coal pneumoconiosis）。

■ AgentEnvelope（record，不可增删字段，不可改名）
  String agent
  String answer
  List<Citation> citations
  List<Action> actions
  RiskLevel riskLevel
  String disclaimer
  List<String> safetyFlags

■ Citation（record）
  String std        // 标准号，如 "GBZ 2.1-2019"
  String clause     // 条款号，如 "6.1"
  String quote      // 原文摘录

■ Action（record）
  String type       // 如 "open_selfcheck"
  String label      // 按钮文字

■ Intent（enum）
  RISK_ASSESS, EDU, SELF_CHECK, TRAINING, MATERIAL, CHITCHAT, UNKNOWN

■ RiskLevel（enum）
  LOW, MEDIUM, HIGH, UNKNOWN

■ Disclaimer（final class + 私有构造）
  常量 DISCLAIMER = "本系统基于大模型构建，所有结果仅供职业健康宣教参考，
不作为医疗诊断依据。如需确诊，请前往正规职业病诊断机构。"
  另提供 static String of() 返回该常量。

■ 包结构（严格按此，不要自创）
  cp-common:   com.cp.common.envelope / com.cp.common.enums / com.cp.common.constant
  cp-knowledge: com.cp.knowledge
  cp-agent:    com.cp.agent, com.cp.agent.agents
  cp-business: com.cp.business
  cp-gateway:  com.cp.gateway

■ 模块依赖方向（单向，不可反向）
  cp-business → cp-agent → cp-knowledge → cp-common
  cp-gateway  → （仅依赖 Spring Cloud Gateway，不依赖业务模块）

■ 最小可运行类
  cp-business 中提供 CpApplication（@SpringBootApplication），
  且能被 mvn package 打出可执行 jar。D1 不写任何业务接口。

════════ 【验收】 ════════

请在项目根目录依次执行，并贴出真实输出：

1) mvn -q -DskipTests package          → 退出码 0
2) docker compose config               → 无语法错误，列出 4 个服务
3) 检查依赖方向：cp-common 不得依赖其他模块（用 mvn dependency:tree 验证 cp-common）
4) 检查 .env 或 compose 中不含任何中文路径 bind mount

任何一条不通过，你必须自行修复后重跑，不要以"已完成"结束。

════════ 【禁令】 ════════

1. 禁止生成任何医学诊断相关代码：不得出现 diagnosis / 确诊 / 开处方 / 读片 字段或接口。
   本项目只做宣教。
2. 禁止发明国标数据。凡是职业接触限值、诊断分期、检查周期等数值，
   data/params.json 中一律写 "__TODO_VERIFY__"，并在同目录生成 README 说明需人工核实。
   不要从你的记忆里填 1 mg/m³ 之类的数字。
3. 禁止引入 Spring AI / MyBatis / Redis 等业务依赖到 D1。
   D1 只允许：spring-boot-starter、spring-boot-starter-web、lombok（可选）、
   spring-cloud-starter-gateway（仅 cp-gateway）。
   中间件在 D2 之后按需引入。
4. 禁止创建我没要求的目录、模块、配置文件、示例 Controller、示例 entity。
5. 禁止修改 README.md 与 开发框架与里程碑.md。
6. 路径含中文与空格：docker-compose 必须使用 named volumes（如 mysql-data:/var/lib/mysql），
   禁止出现 ./data:/var/lib/mysql 这类 bind mount。
7. 禁止提交 .git 操作。禁止 git commit / git init 之外的操作。
8. 不要向我提问。遇到不确定，按"最小可编译、不发明数据"的原则自行决定，
   并把该决定写进【报告】的"自行决定"一节。

════════ 【报告】 ════════

完成后输出，不要省略：

一、文件清单（新增/修改，按路径树展示）
二、验收结果（4 条命令的真实输出片段）
三、自行决定（你替我做主的地方 + 理由）
四、遗留问题（D2 需要补的东西，明确写"需要人工核实国标数值"）
五、下一阶段建议（不超过 3 条）
```

---

## 4. D2 提示词（预告，等 D1 绿了再用）

D2 只做 **RAG 检索跑通**，不接 Agent。骨架同 §2 六段，关键差异：

- **目标**：`cp-knowledge` 实现 `ClauseChunker` + `Retriever`（先只写 BM25 实现）+ `CitationService`，加一个 `@SpringBootTest` 用 20 条 QA 断言命中条款号。
- **契约**：`record ClauseChunk(String std, String clause, String section, String text)`；`record Hit(ClauseChunk chunk, double score)`；`Retriever.search(String q, int topK) -> List<Hit>`。
- **验收**：20 条用例命中率 ≥ 15/20；检索为空时返回空列表而不是抛异常。
- **禁令**：不许上向量库、不许调云端 embedding（那是 D4 的事）；不许把标准原文写进代码，必须从 `data/standards/` 读文件。
- **前置**：你先手工准备好 `data/standards/*.md` 并核过条款号——**这一步 Codex 替代不了，它没有可信的国标原文。**

---

## 5. Codex 常见翻车 & 补救话术

| 翻车表现 | 说明 | 追问话术 |
|---|---|---|
| 一次生成 40 个文件、跑不起来 | 没有停止条件 | "只保留能通过 `mvn package` 的最小集合。删掉其余文件，然后重跑验收。" |
| 自己加了 `DiagnosisController` | 边界意识缺失 | "删除所有诊断相关类。这个项目的合法输出只有 AgentEnvelope，且 safetyFlags 必须包含 no_diagnosis。" |
| 往 params.json 填了具体限值 | 幻觉数据 | "把所有数值改成 `__TODO_VERIFY__`，并生成 README 说明必须人工核实来源。" |
| 说"已完成"但没跑命令 | 最常见 | "逐条执行【验收】的 4 条命令，把真实 stdout/stderr 贴出来。未执行视为未完成。" |
| 引入 20 个依赖 | 失控 | "D1 只允许 spring-boot-starter + web + gateway。其他依赖全部移除。" |
| compose 用 `./data` 挂载 | 中文路径炸 | "改用 named volumes。检查整个 compose 文件不含相对路径挂载。" |
| 版本解析失败就乱写 | 依赖地狱 | "锁定到 Maven Central 实际可解析的版本，不要使用 SNAPSHOT 或不存在的小版本。" |

---

## 6. 为什么这些约束值得写这么细

竞赛项目里，**脚手架阶段埋的坑，全部要在演示当天还**：

- 依赖方向错了 → D5 想加 Agent 时发现循环依赖，重构半天
- 信封字段没定死 → 前端做完了，后端加一个字段，前端崩
- 中文路径 bind mount → 换个电脑演示就起不来
- 让模型填了限值 → 答辩被专家问倒

**D1 花的这半天，是给 D2–D14 省下来的。** Codex 很快，但它不会替你想清楚"什么不该做"——那部分是提示词的工作，也是你的工作。
