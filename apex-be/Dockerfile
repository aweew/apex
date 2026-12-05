# syntax=docker/dockerfile:1.4

FROM maven:3.9.9-eclipse-temurin-17 AS builder

WORKDIR /workspace
COPY apex-be/pom.xml apex-be/pom.xml
COPY apex-be/.mvn/settings-docker.xml apex-be/.mvn/settings-docker.xml
RUN --mount=type=cache,id=apex-maven-repository,target=/root/.m2,sharing=locked \
    mvn --settings apex-be/.mvn/settings-docker.xml \
    -f apex-be/pom.xml dependency:go-offline -B

COPY apex-be/src apex-be/src
RUN --mount=type=cache,id=apex-maven-repository,target=/root/.m2,sharing=locked \
    mvn --settings apex-be/.mvn/settings-docker.xml \
    -f apex-be/pom.xml package -DskipTests -B \
    && jar_path="$(find apex-be/target -maxdepth 1 -type f -name 'apex-be-*.jar' ! -name '*.original' -print -quit)" \
    && test -n "$jar_path" \
    && cp "$jar_path" /workspace/app.jar

FROM eclipse-temurin:17-jre-jammy

ENV LANG=C.UTF-8 \
    LC_ALL=C.UTF-8 \
    PYTHONUNBUFFERED=1 \
    PYTHONIOENCODING=utf-8 \
    PYTHONUTF8=1

RUN apt-get update \
    && apt-get install -y --no-install-recommends ca-certificates curl python3 python3-pip \
    && rm -rf /var/lib/apt/lists/* \
    && groupadd --system apex \
    && useradd --system --gid apex --home-dir /app --create-home apex

WORKDIR /app
COPY scripts/market_data/requirements.txt scripts/market_data/requirements.txt
# 与 Maven 一致默认走国内镜像，海外构建可用 --build-arg PIP_INDEX_URL=https://pypi.org/simple 覆盖
ARG PIP_INDEX_URL=https://mirrors.aliyun.com/pypi/simple/
RUN python3 -m pip install --no-cache-dir --default-timeout=120 \
    --index-url "$PIP_INDEX_URL" -r scripts/market_data/requirements.txt

COPY --from=builder /workspace/app.jar apex-be/app.jar
COPY scripts/market_data scripts/market_data
RUN mkdir -p /app/.mx_output /app/apex-be/logs \
    && chown -R apex:apex /app

USER apex
WORKDIR /app/apex-be
EXPOSE 8080

ENTRYPOINT ["java", "-jar", "/app/apex-be/app.jar"]
