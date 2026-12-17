# syntax=docker/dockerfile:1.7

FROM eclipse-temurin:21-jdk-alpine AS builder

WORKDIR /workspace

ARG SERVICE_NAME

COPY gradlew gradle.properties settings.gradle build.gradle ./
COPY gradle ./gradle
COPY config ./config
COPY common-library ./common-library
COPY ai-service ./ai-service
COPY api-gateway ./api-gateway
COPY auth-service ./auth-service
COPY cashflow-service ./cashflow-service
COPY catalog-service ./catalog-service
COPY inventory-service ./inventory-service
COPY kitchen-service ./kitchen-service
COPY order-service ./order-service
COPY recipe-service ./recipe-service
COPY table-service ./table-service

RUN --mount=type=cache,target=/root/.gradle,sharing=locked \
    test -n "${SERVICE_NAME}" \
    && sed -i 's/\r$//' gradlew \
    && chmod +x gradlew \
    && ./gradlew ":${SERVICE_NAME}:bootJar" -PexcludeLocalConfig=true -x test --no-daemon \
    && JAR_FILE="$(find "${SERVICE_NAME}/build/libs" -maxdepth 1 -type f -name '*.jar' ! -name '*-plain.jar' ! -name '*-stubs.jar' | head -n 1)" \
    && test -n "${JAR_FILE}" \
    && cp "${JAR_FILE}" /workspace/app.jar

FROM eclipse-temurin:21-jre-alpine AS runtime

RUN addgroup -S appgroup && adduser -S appuser -G appgroup

WORKDIR /app

COPY --from=builder --chown=appuser:appgroup /workspace/app.jar /app/app.jar

USER appuser

ENV JAVA_OPTS="-XX:MaxRAMPercentage=75.0 -XX:+UseG1GC -Djava.security.egd=file:/dev/./urandom"

ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]
