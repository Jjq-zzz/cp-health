# 基于多 Agent 的尘肺病职业健康预防系统

面向接尘作业工人与职业卫生学习者，提供岗位分级、职业健康科普、症状自查、岗前培训和宣教物料。另有现场防护识别和班组风险汇总。系统用于职业健康宣教，个人诊断和医学影像判读由有资质的机构完成。

## 启动

### 离线演示

在项目根目录运行以下命令。首次构建需下载 Maven 依赖，依赖已缓存后可断网运行。默认在 8080 端口提供页面，并使用文件型 H2 保存档案。

~~~powershell
powershell -File scripts/start-demo.ps1
~~~

在工人模式输入演示数据「我是掘进工，干了五年，粉尘浓度6.2，游离二氧化硅30%，劳动强度II级」，可查看岗位分级和条款引用。缺少实测数据时可查看追问和未判定分支。档案支持 Markdown 下载与浏览器打印，打印时选择保存为 PDF。

### 完整部署

准备 Java 17 或更高版本、Maven 和已启动的 Docker。以下命令构建应用并启动完整 Compose 配置。

~~~powershell
mvn -B package "-Dcp.business.build-name=cp-business-full"
docker compose -f docker-compose.yml -f docker-compose.full.yml --profile full up -d --wait
python tools/check_full_deployment.py http://127.0.0.1:18184 --distributed
~~~

完整部署默认入口为 http://127.0.0.1:18184，MySQL 和 Kafka 的宿主机端口分别为 13306 和 19092。需要换端口时，在启动前设置 CP_GATEWAY_PORT、CP_MYSQL_PORT 或 CP_KAFKA_PORT，并使用更新后的网关地址验收。Compose 端口仅绑定本机，默认凭据供本地开发使用。也可用 [完整启动脚本](scripts/start-full.ps1) 让中间件在 Docker 中运行、三个 Java 进程在宿主机运行。

### 容器镜像

单机演示形态可打成镜像，交给任意能运行容器的环境（云主机、容器平台）部署。镜像内只含可执行 jar 与语料、限值参数、模板，不含源码、构建缓存、密钥与本地档案库。

~~~powershell
docker build -t cp-health:1.0.0 .
docker run -d --name cp-health -p 8080:8080 `
  -e CP_LLM_BASE_URL=<你的模型地址> `
  -e CP_LLM_MODEL=<模型名> `
  -e CP_LLM_API_KEY=<你的密钥> `
  -v cp-archive:/app/data `
  cp-health:1.0.0
~~~

首次创建命名卷时，镜像内的语料与参数会复制进卷；之后档案库写入同一个卷，重建容器不丢档案。健康检查访问 `/api/health`，`llmConfigured` 为 `true` 表示模型配置已生效。不传模型变量时页面与档案仍可打开，但问答会走离线规则分支。

### Render 部署

仓库根目录的 [render.yaml](render.yaml) 是 Render 蓝图。把仓库推到 GitHub 后，在 Render 新建 Blueprint 并指向该仓库即可，构建与运行都在 Render 侧完成，本机不参与。

部署前需知的三点限制：免费档 512MB 内存、闲置 15 分钟休眠（首次访问约 50 秒冷启动）、无持久磁盘（档案库在重启后清空）。需要长期在线和持久档案时，把 `plan` 改为 `starter` 并挂载磁盘。

三个模型变量通过 Render 后台的 Environment 填写，不进仓库。容器监听平台注入的 `PORT`，本地未注入时回落到 8080。



| 组件 | 单机演示 | 完整部署 |
|---|---|---|
| 应用入口 | Spring Boot 同进程直调 | Gateway → 业务服务 → Dubbo Triple Agent 服务 |
| 服务发现与配置 | 本地配置 | Nacos 注册与配置中心 |
| 会话与限流 | 进程内存 | Redis |
| 档案 | H2 | MySQL 与已完成的 MongoDB 物料记录 |
| 物料生成 | 同步离线模板或在线模型 | MongoDB 任务状态、Kafka 异步处理 |
| 检索 | 条款 BM25 与准入门控 | 同一检索逻辑，可选本地字符向量重排 |

## 真实模型和检索验收

配置 CP_LLM_BASE_URL、CP_LLM_MODEL 和 CP_LLM_API_KEY 后，文本模型使用 Spring AI ChatClient。可设置 CP_LLM_ADAPTER=compatible 切换到原兼容客户端。照片需要支持图像输入的模型端点，无法识别时可改用文字描述。真实模型抽取可运行 [模型联调脚本](tools/live_llm_check.py)，随后对运行地址复跑 [端到端验收](tools/check_full_deployment.py)。

检索默认使用 BM25。设置 CP_KNOWLEDGE_VECTOR_RERANK=true 可对已达阈值的候选条款启用本地字符向量重排。两种方式的检索表现以自动产物为准：正例检出率（topK 内命中）与首位命中率（rank=1）分列见[当前评测报告](evals/report-20261211-1815.md)，两者含义不同、不能互相代替；重排是否劣化由 VectorEvaluationTest 断言四类通过数不下降。本文不再手写命中数字。客户端显示收到安全校验后首段的耗时，完整信封保留引用、行为按钮和安全标记。

## 规模与验收

知识库收录 50 条条款；离线评测覆盖 43 条评测用例，分正例、负例、对抗样本、鲁棒性四类；`mvn -o -B test` 全量 215 项自动化测试通过，其中含 1 项评测（EvalRunner，每次构建会在 `evals/` 生成一份报告）。编排层包含 5 个业务 Agent。按上文演示输入复核，分级指数 G ≈ 26.57、Ⅳ级。

## 项目入口

- cp-common 定义统一 AgentEnvelope 和免责文案。
- cp-knowledge 提供条款检索、准入和引用回填。
- cp-agent 实现编排、规则和模型适配。
- cp-business 提供业务、会话、档案和静态前端。
- cp-gateway 提供分布式部署的统一入口。

档案使用匿名会话编号作为访问凭据。使用完毕可在页面删除本会话的档案及已保存的宣教物料。更多细节见 [开发框架](开发框架与里程碑.md)、[数据说明](data/README.md)、[演示脚本](docs/demo-script.md)和[数据飞轮](docs/data-flywheel.md)。

完整版的可复跑证据见 [验收记录](docs/full-verification.md)，浏览器操作见 [新版演示录像](deliverables/完整版演示.webm)。
