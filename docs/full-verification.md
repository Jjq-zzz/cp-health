# 完整版验收记录

验收日期为 2026 年 12 月 9 日。测试使用虚构的岗位、症状和训练会话。

| 检查 | 结果 |
|---|---|
| 离线 Maven 回归 | 215 项测试通过，其中包含 Spring AI 协议、向量重排对照和 1 项离线评测（EvalRunner）。 |
| 单机演示 | H2 下通过实测分级、缺参、拒答、自查、15 题培训、物料、档案导出及删除。该轮客户端首段为 13 至 309 毫秒。 |
| 全量 Compose | Agent、业务、Gateway、Nacos、MySQL、Redis、MongoDB、Kafka 八个容器健康。通过同一套业务闭环，物料经 Kafka 生成并由 MongoDB 保存。最新一次客户端首段为 37 至 588 毫秒。 |
| 会话恢复 | 业务容器重启后，从 Redis 恢复正在进行的风险追问。 |
| 异步恢复与去重 | Kafka 停机期间接单。恢复后约 6 秒完成任务。重复投递同一任务编号，仍只有一份稿件和一条档案。 |
| 浏览器与 PDF | 验证工人模式、症状自查、学生逐题培训、宣教物料与档案打印。抽查一页中文档案，包含分级、自查建议和免责说明。 |
| 知识与边界 | 43 条离线评测全部通过。正例检出率（topK 内命中）8/8、首位命中率（rank=1）7/8，两列分列见[当前评测报告](../evals/report-20261211-1815.md)；重排未劣化由 `VectorEvaluationTest` 断言四类通过数不下降。 |
| 偏好数据 | 20 条虚构偏好样本格式验证通过，已交付标注与评测流程。 |

完整响应首段在安全校验之后发送。时延数字仅代表本机离线及容器验收，真实模型时延需另测。当前尚未配置真实文本和视觉模型，已有协议、规则和替身测试证据。实际模型的结构化抽取、对抗回答、视觉识别效果及真模型超时降级仍待联调。数据飞轮交付到设计与偏好样本阶段，尚未开展训练。

## 评测怎么跑

`cp-agent/pom.xml` 已为 surefire 显式声明 include：默认四条规则（`**/*Test.java`、`**/*Tests.java`、`**/*TestCase.java`、`**/Test*.java`）外加 `**/EvalRunner.java`，因此常规 `mvn -o -B test` 就会执行评测，不必再单独指定。只跑评测时用：

```
mvn -o -B -pl cp-agent -Dtest=EvalRunner -DfailIfNoSpecifiedTests=false test
```

每次构建会在 `evals/` 生成一份 `report-yyyyMMdd-HHmm.md` 评测报告，需要时自行归档；当前不做自动清理。

- [启动说明](../README.md)
- [端到端验收脚本](../tools/check_full_deployment.py)
- [当次离线评测](../evals/report-20261209-2243.md)
- [真实模型联调状态](live-llm-check.md)
- [新版演示录像](../deliverables/完整版演示.webm)
