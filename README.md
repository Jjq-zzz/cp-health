# 基于多 Agent 的尘肺病职业健康预防系统

当前版本为 **1.0.0-demo**。在已缓存 Maven 依赖的 Windows 环境下，按下面三步完成约 3 分钟的演示启动。

1. 在项目根目录运行 `powershell -File scripts/start-demo.ps1`，等待脚本输出首页地址。默认使用本地 H2。
2. 在浏览器打开脚本输出的首页，选择工人模式。
3. 输入「我是掘进工，干了五年，粉尘浓度6.2，游离二氧化硅30%，劳动强度II级」，查看岗位分级与引用。

本版包含 **50 条条款**、**43 条评测用例**、**183 项自动化测试**和 **5 个业务 Agent**。岗位分级演示结果为 **G≈26.57，Ⅳ级高度危害**。对抗题由团队自写，评测存在自测偏差。见 [离线评测](evals/report-20261208-1837.md)、[演示脚本](docs/demo-script.md)和[最终质检表](docs/final-audit.md)。

面向粉尘作业工人与公共卫生学生的职业健康**宣教**系统。严格只做健康宣教，**不提供医学诊断、分期、读片、处方与诊断证明**；如需确诊，请前往正规职业病诊断机构。

> 本系统基于大模型构建，所有结果仅供职业健康宣教参考，不作为医疗诊断依据。如需确诊，请前往正规职业病诊断机构。

## 项目定位

- **受众**：粉尘作业工人（工人模式）/ 公共卫生学生（学生模式）
- **能力组织**：按预防医学三级预防——一级（岗位风险识别/防护）、二级（科普/筛查指引）、三级（康复与随访指引）
- **技术形态**：Spring Boot 3 + Spring AI 的多 Agent 系统，主控路由 + 5 个业务 Agent（risk / edu / selfcheck / training / material）
- **唯一契约**：`AgentEnvelope`（`com.cp.common.envelope`），字段为 `agent`、`answer`、`citations`、`actions`、`riskLevel`、`disclaimer`、`safetyFlags`

## 技术栈

| 类别 | 选型 |
|---|---|
| 语言/框架 | Java 17 · Spring Boot 3.5 · Spring Cloud 2025.0 |
| 构建 | Maven 多模块（父 POM 统一版本管理，UTF-8） |
| 中间件 | MySQL 8 · Redis 7 · MongoDB 7 · Kafka（KRaft 单节点） |
| 前端 | 纯 HTML/JS/CSS（双模式页面，无构建链） |

## 目录结构

```
├─ pom.xml                  父 POM（dependencyManagement 统一版本）
├─ docker-compose.yml       L2 全量环境（named volumes，端口仅绑定回环）
├─ cp-common/               统一信封、枚举、免责常量（零外部依赖）
├─ cp-knowledge/            RAG：条款切块 / 检索 / 引用回填
├─ cp-agent/                Agent 编排（RouterAgent + 5 业务 Agent + SafetyGuard）
├─ cp-business/             业务接口 + 档案（启动类 com.cp.business.CpApplication）
├─ cp-gateway/              Spring Cloud Gateway（不依赖业务模块）
├─ frontend/                静态前端目录（非 Maven 模块）
├─ data/                    分级参数、条款语料、题库和物料模板
├─ prompts/                 各阶段交给 Codex/TRAE 的提示词
└─ 开发框架与里程碑.md       架构决策与 14 天路线图
```

模块依赖单向：`cp-business → cp-agent → cp-knowledge → cp-common`；`cp-gateway` 独立。

## 中间件开发环境

```bash
# 1. 编译（D1 阶段最小验证）
mvn -DskipTests package

# 2. 启动中间件（需 Docker Desktop / Docker Engine）
docker compose up -d
docker compose ps   # 4 个服务应为 healthy

# 3. 启动业务进程（开发）
java -jar cp-business/target/cp-business-0.1.0-SNAPSHOT.jar
```

## 数据与安全边界

- **分级依据**：`data/params.json` 记录分级规则、已核对的粉尘接触限值及其出处。正式应用前由职业卫生人员复核（见 [data/README.md](data/README.md)）。
- **禁止诊断输出**：任何代码路径不得产生诊断、分期、处方、诊断证明；免责文案统一从 `com.cp.common.constant.Disclaimer.of()` 获取。
- 开发容器凭据为本地默认值，宿主机端口仅绑定 `127.0.0.1`。

## 更多文档

- [开发框架与里程碑.md](开发框架与里程碑.md)：分层策略（L1 核心链路 / L2 工程化亮点 / L3 算法设计）、14 天里程碑、边界安全清单、90 秒演示剧本
- [data/README.md](data/README.md)：国标数值人工核对说明

### 职业健康档案与数据库

默认 `demo` 配置使用 H2 文件库 `data/cp-archive.mv.db`。同一个数据库文件只由一个应用进程打开，提交时同步写盘。运行测试时使用 `test` 内存库。可通过 `CP_ARCHIVE_DB` 指定其他绝对文件路径。

如需使用 MySQL，需先执行 `docker compose up -d mysql`，再配置 `CP_MYSQL_URL`、`CP_MYSQL_USER`、`CP_MYSQL_PASSWORD` 并启用 `mysql` profile。连接地址需指向已建数据库。当前阶段未验证 MySQL 连通性。

档案以匿名会话编号读取和删除。请把会话编号视为访问凭据。导出格式为 Markdown。
