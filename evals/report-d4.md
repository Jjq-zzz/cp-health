# D4 验收报告（自然语言入口：路由 + 槽位抽取 + 输出安全层）

验收时间：2026-12-08
验收方式：实跑 `mvn test` / 依赖树检查 / 源码审阅
结论：**通过**。发现 1 个测试基础设施缺陷，已修复；架构与用例质量高于预期。

---

## 一、检查项

| # | 检查项 | 结果 | 证据 |
|---|---|---|---|
| 1 | 全量构建 | ✅ | BUILD SUCCESS，6 模块 |
| 2 | 全量测试 | ✅ 71 个 | knowledge 9 + agent 62（编排 37 / 客户端 6 / 分级 19） |
| 3 | 禁用依赖 | ✅ 无 | 无 spring-ai / openai / langchain / okhttp / retrofit / okio |
| 4 | 不调 SDK，JDK HttpClient | ✅ | `JdkHttpTransport` 仅用 `java.net.http` |
| 5 | Prompt 外置 | ✅ | `resources/prompts/extract-risk.md`、`route.md` |
| 6 | 测试不联网 | ✅ | 全部走 `MockLlmClient` / `FakeTransport` |
| 7 | 无 Key 可全绿 | ✅ | `ChatOrchestrator(agent, null)` 离线模式有专门用例 |
| 8 | 拦截时零模型调用 | ✅ | `blockedInputMakesZeroModelCalls` 断言 `calls()==0` |
| 9 | 输出侧诊断拦截 | ✅ | `SafetyGuard` + `blocked_output` |
| 10 | 免责强制注入 | ✅ | 所有信封断言 `disclaimer == Disclaimer.of()` |
| 11 | 未实现意图不写假功能 | ✅ | 返回「该能力建设中」占位信封 |
| 12 | D2/D3 成果未被破坏 | ✅ | knowledge 9、risk 19 仍全绿 |
| 13 | 端到端 | ✅ | 「我是掘进工，干了五年，偶尔戴口罩」→ grade=UNDETERMINED、dustType=SILICA、examInterval 存在 |

---

## 二、发现的缺陷（已修复）

### Mockito 无法初始化，导致 2 个用例报错

```
java.lang.IllegalStateException: Could not initialize plugin: interface org.mockito.plugins.MockMaker
Caused by: Mockito is self-attaching ... will no longer work in future releases of the JDK
```

原测试用 `mock(HttpClient.class)` 造测试替身。JDK 21 起对自附加代理的限制趋严，
inline mock maker 初始化失败——**代码本身没问题，测试基础设施绑错了对象**。

### 修法：把接缝从 `HttpClient` 收窄为单方法接口

新增 `HttpTransport`（`Reply post(url, jsonBody, timeout, bearerToken)`）+ `JdkHttpTransport` 默认实现。
测试改为手写 `FakeTransport`，只依赖 JDK + JUnit，不再引入任何 mock 框架。

附带收益：
- `OpenAiCompatibleClient` 不再依赖 `HttpResponse` 这类宽接口，可测性提升；
- 断言从「verify(mock)」变成「记录调用的列表」，失败时信息更可读；
- 新增 3 个原本没有的用例：Bearer 头按需携带、base-url 自动补 `/v1/chat/completions`、中断标记不被吞。

修复后：`Tests run: 6, Failures: 0`。

> 一个方向性提醒：**测试替身的选择要跟着依赖的形状走**。
> 依赖是一个抽象类（HttpClient），mock 它就是把自己绑在字节码工具上；
> 依赖是一个单方法接口，手写实现 5 行就够。

---

## 三、一处我先前的误判（更正）

我一度怀疑 `cp-agent/src/main/resources/com/cp/agent/llm/application.yml` 放错了位置。
实际上 `LlmSettings.load()` 用的是 `LlmSettings.class.getResourceAsStream("application.yml")`，
**包内相对读取是有意为之**，注释也写明了目的：避免将来接入宿主应用时被同名资源遮蔽。

这不是 bug。但有一个后续注意点：D5 接入 Spring Boot 后，该文件**不会被 Spring 自动加载**，
必须在 `cp-business` 里显式构造 `LlmSettings`（或 `spring.config.import`）。

---

## 四、残留风险

| # | 风险 | 影响 | 建议 |
|---|---|---|---|
| 1 | 真实模型从未被调用过 | `LlmSlotExtractor` 只验证了 JSON 解析与回退，未验证真实口语 → 槽位 | D5 前用真实 Key 跑 10 句工地口语，记录抽取准确率 |
| 2 | 工种词表覆盖窄 | 现测 掘进/凿岩→SILICA、采煤/炮采→COAL | 补 综掘机司机、打眼工、爆破工、出渣工、喷浆工、石材切割 |
| 3 | 其他 4 个意图是占位 | 演示若点到「科普/自查/培训/物料」会显示「建设中」 | D5–D6 优先补科普与自查（演示路径） |
| 4 | 规则路由的覆盖率未知 | 真实提问可能大量落到 UNKNOWN | 用 30 句真实提问测路由命中率 |
| 5 | Mockito 仍在测试类路径 | 无实际引用，不构成风险 | 可无视 |

---

## 五、下一步（D5）

1. `cp-business` 暴露 `POST /api/chat`（SSE 流式）与 `GET /api/health`。
2. 会话状态（内存实现 + 接口预留 Redis 实现），支撑「追问补充缺失字段」。
3. 统一异常处理 + 请求日志（含 token 用量），让答辩时能展示成本。
4. `LlmSettings` 在 Spring 下显式装配，Key 走环境变量，禁止写进配置文件。
5. 仍不写前端（D7 才做），用 `curl` / 测试客户端验证。

---

## 六、一句话总结

D4 的**行为设计是对的**：拦截在模型之前、失败回退到规则、未实现就明说没实现。
唯一翻车的地方跟业务无关——测试为了省事去 mock 了一个抽象类，
而这个项目的所有测试都应该能在没有网络、没有 Key、没有字节码工具的机器上跑绿。
