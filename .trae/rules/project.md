# 项目规则

- 使用 Java 17 和 UTF-8。Spring Boot 3.5.11 与 Spring Cloud 2025.0.1 由父 POM 统一管理。
- 基础包为 `com.cp`。公共契约使用 `common.envelope`、`common.enums`、`common.constant`，其余模块使用 `knowledge`、`agent`（含 `agent.agents`）、`business`、`gateway`。
- 模块依赖沿 `cp-business → cp-agent → cp-knowledge → cp-common`。`cp-gateway` 独立管理网关依赖，`frontend/` 为独立静态目录。
- D1 使用 `AgentEnvelope` 作为统一响应契约，字段为 `agent`、`answer`、`citations`、`actions`、`riskLevel`、`disclaimer`、`safetyFlags`。业务启动类为 `com.cp.business.CpApplication`。
- 系统仅用于职业健康宣教。禁止提供医学诊断、分期、读片、处方和诊断证明。免责文案统一从 `Disclaimer.of()` 获取。
- 粉尘限值及相关规则在完成核验前使用 `__TODO_VERIFY__`，禁止引用待核实的参数进行评估。
- MySQL、Redis、MongoDB 与 Kafka 的开发容器使用命名卷，宿主机端口仅绑定回环地址。默认凭据及单节点设置用于本地开发。

> 本系统基于大模型构建，所有结果仅供职业健康宣教参考，不作为医疗诊断依据。如需确诊，请前往正规职业病诊断机构。
