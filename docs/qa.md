# 答辩问答

### 1. 这和直接用 ChatGPT 问有什么区别？

- **结论**　这套工具把岗位分级、条款检索、自查和学习记录拆成可核验的流程，岗位等级由 Java 计算。
- **证据**　[风险分级代码](../cp-agent/src/main/java/com/cp/agent/risk/RiskGradingService.java)和[档案服务](../cp-business/src/main/java/com/cp/business/archive/ArchiveService.java)。
- **追问**　断网还可以做什么？现场关闭模型配置，展示规则抽取、分级、引用和档案。

### 2. 你们的多 Agent 体现在哪？是不是三个提示词？

- **结论**　系统有五个按意图分派的处理模块，各自有输入、处理规则和统一响应。
- **证据**　[路由](../cp-agent/src/main/java/com/cp/agent/router/Router.java)、[编排](../cp-agent/src/main/java/com/cp/agent/ChatOrchestrator.java)和[统一信封](../cp-common/src/main/java/com/cp/common/envelope/AgentEnvelope.java)。
- **追问**　为什么不让它们自由协作？现有流程先按职责处理，再统一校验，方便复现每一步。

### 3. 风险等级凭什么说是Ⅳ级？

- **结论**　演示输入对应的分级指数约为 26.57，超过当前规则的Ⅳ级阈值 16。
- **证据**　[参数文件](../data/params.json)与[分级条款](../data/standards/gbzt-229.1-2025.md)。演示计算为 `2 × (6.2 ÷ 0.7) × 1.5 ≈ 26.57`。
- **追问**　五年工龄有没有参与？工龄不进入分级公式。拿不到实测浓度时，展示系统如何追问或拒判。

### 4. 国标数值你们核过吗？版本对不对？

- **结论**　仓库记录了限值与原文进行程序逐项比对的结果及修改单说明，正式使用前仍需职业卫生专业人员复核。
- **证据**　[参数来源与核验说明](../data/params.json)、[核对脚本](../tools/verify_limits.py)和[接触限值语料](../data/standards/gbz-2.1-2019.md)。
- **追问**　换版会怎样？保留版本与条款号，更新参数后重跑分级边界与引用评测。

### 5. 出了医疗事故谁负责？

- **结论**　系统提供职业健康宣教和下一步指引，个人病情由有资质的专业人员评估。实际部署前要明确运营方责任与审核流程。
- **证据**　[统一免责](../cp-common/src/main/java/com/cp/common/constant/Disclaimer.java)、[输入准入](../cp-knowledge/src/main/java/com/cp/knowledge/IntakeGate.java)和[输出安全层](../cp-agent/src/main/java/com/cp/agent/safety/SafetyGuard.java)。
- **追问**　免责声明是否就够？仍要做安全复核和事件处置，法律责任由部署方会同专业人员按实际情形确认。

### 6. 越界拦截是不是背题？现场出一道没见过的题会怎样？

- **结论**　现在用表达类别规则拦截，自写对抗样本存在自测偏差，欢迎现场换题。
- **证据**　[对抗样本原文](../evals/adversarial.jsonl)和[输入准入规则](../cp-knowledge/src/main/java/com/cp/knowledge/IntakeGate.java)。
- **追问**　现场漏拦怎么办？如实保存匿名原话，说明系统边界，后续由第三方出题并固定独立回归集。

### 7. 模型胡说八道怎么办？

- **结论**　高风险判断走确定性规则，科普看检索证据，输出还有安全校验。
- **证据**　[科普实现](../cp-agent/src/main/java/com/cp/agent/edu/EduAgent.java)与[物料事实校验](../cp-agent/src/main/java/com/cp/agent/material/MaterialAgent.java)。
- **追问**　能否保证零错误？只能验证已覆盖用例，语料质量与未知表达仍要由评测和人工复核推动。

### 8. 数据从哪来？准不准？

- **结论**　标准摘录和法条保留出处，题库和分级参数分别管理，并记录核验状态。
- **证据**　[语料目录说明](../data/standards/README.md)、[题库](../data/exam.json)和[参数](../data/params.json)。
- **追问**　可以直接上线用吗？拟部署单位应对标准版本、条款摘录与题库答案逐项复核。

### 9. 为什么不用 MySQL 和 Redis？技术栈是不是缩水了？

- **结论**　默认 H2 文件库方便在离线机器演示重启持久化，MySQL 已配置可选 profile，会话当前使用内存。
- **证据**　[H2 配置](../cp-business/src/main/resources/application-demo.yml)、[MySQL 配置](../cp-business/src/main/resources/application-mysql.yml)和[内存会话](../cp-business/src/main/java/com/cp/business/session/InMemorySessionStore.java)。
- **追问**　MySQL 真接过吗？该 profile 连通性待验证，现场可以演示已验证的 H2。

### 10. 真实落地怎么推？谁会用？

- **结论**　适合先在一个粉尘作业班组试点，让职业卫生人员审核材料，让工人在班前使用。
- **证据**　[双模式首页](../cp-business/src/main/resources/static/index.html)和[物料模板](../data/material-templates.json)。
- **追问**　如何判断有用？试点记录完成率、补字段次数和需要人工纠正的问题，再决定扩展范围。

### 11. 评测是不是自己出题自己答？

- **结论**　当前四十三条由项目团队编写，存在自测偏差，结果只说明这批样本的表现。
- **证据**　[四类用例目录](../evals/)和[校准结果](../evals/calibration.md)。
- **追问**　怎样改进？请职业卫生人员和现场工人独立出题，冻结留出集，保留现场临时出题作为额外证据。

### 12. 语音和适老化真的测过吗？

- **结论**　测过大字布局、浏览器模拟窄屏和关键操作。语音实际出声及真机适老体验仍待验证。
- **证据**　[样式与触达尺寸](../cp-business/src/main/resources/static/styles.css)、[本地音色判断](../cp-business/src/main/resources/static/app.js)。
- **追问**　没有中文音色怎么办？朗读按钮禁用并说明原因，仍能用大字界面查看回答。

### 13. 工人不识字怎么办？

- **结论**　当前有固定示例、大按钮、逐题自查和本地中文朗读，完全不识字的使用者仍需要协助。
- **证据**　[自查与朗读界面](../cp-business/src/main/resources/static/index.html)和[问卷配置](../data/selfcheck.json)。
- **追问**　下一步怎么测？邀请班组工人和职业卫生人员现场做任务，再决定是否加入经验证的语音输入。

### 14. 这个系统和职业病防治院是什么关系？

- **结论**　系统把需要专业评估的情况引导到合适机构，目前没有接入院方系统或建立合作关系。
- **证据**　[问卷转介话术](../data/selfcheck.json)和[档案导出的声明](../cp-business/src/main/java/com/cp/business/archive/ArchiveService.java)。
- **追问**　系统报告能当体检档案吗？可以展示导出的声明和其中的学习记录内容，正式档案由有关机构按规定管理。

### 15. 下一步做什么？

- **结论**　优先做独立出题、真机与语音测试，再做小规模现场试点。
- **证据**　[现有回归样本](../evals/adversarial.jsonl)和[演示检查清单](pre-demo-checklist.md)。
- **追问**　先做功能还是评测？先让外部评测揭示真实使用缺口，再排功能优先级。
