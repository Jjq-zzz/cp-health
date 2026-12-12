# 镜像构建：先用 Maven 打可执行 jar，再放进精简 JRE，运行层不保留源码与构建缓存。
FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /src
# 容器内直连中央仓库会 TLS 握手中断，构建阶段统一走国内镜像源。
COPY docker/maven-settings.xml /root/.m2/settings.xml
# 只复制构建真正需要的源码与 POM：Dockerfile 或文档改动不会让依赖重新下载。
COPY pom.xml .
COPY cp-common/pom.xml cp-common/
COPY cp-knowledge/pom.xml cp-knowledge/
COPY cp-agent/pom.xml cp-agent/
COPY cp-business/pom.xml cp-business/
COPY cp-gateway/pom.xml cp-gateway/
COPY cp-common/src cp-common/src
COPY cp-knowledge/src cp-knowledge/src
COPY cp-agent/src cp-agent/src
COPY cp-business/src cp-business/src
COPY cp-gateway/src cp-gateway/src
# 只打包业务服务及其依赖模块；跳过测试编译，产物名固定为 app.jar。
# wagon 重试参数用于应对中央仓库偶发的中断，避免一次网络抖动就让构建失败。
RUN mvn -B -q -Dmaven.test.skip=true -pl cp-business -am package \
    -Dcp.business.build-name=app \
    -Dmaven.wagon.http.retryHandler.count=3 \
    -Dmaven.wagon.httpconnectionManager.ttlSeconds=120

FROM eclipse-temurin:17-jre-jammy
# curl 只用于健康检查；装完立刻清掉 apt 列表，避免镜像里留多余层。
RUN apt-get update \
    && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/* \
    && useradd --create-home --uid 10001 cp

WORKDIR /app
# COPY 隐式创建的父目录属主是 root，非 root 用户就写不了档案库；这里显式建目录并授权。
RUN mkdir -p /app/data && chown cp:cp /app /app/data
COPY --from=build --chown=cp:cp /src/cp-business/target/app.jar /app/app.jar
# 语料、限值参数与模板是运行必需数据，随镜像一起分发；档案库文件不在此列。
COPY --chown=cp:cp data/standards /app/data/standards
COPY --chown=cp:cp data/params.json data/exam.json data/selfcheck.json data/material-templates.json /app/data/

USER cp

# 只保留 JVM 参数；模型地址、模型名与密钥一律由运行时注入，镜像内不出现任何密钥变量。
# 托管平台（如 Render）会注入 PORT，容器必须监听该端口；本地未注入时回落到 8080。
ENV JAVA_OPTS="-XX:MaxRAMPercentage=65"
EXPOSE 8080

HEALTHCHECK --interval=30s --timeout=3s --start-period=60s --retries=3 \
    CMD curl -fsS "http://127.0.0.1:${PORT:-8080}/api/health" || exit 1

ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar --server.port=${PORT:-8080}"]
