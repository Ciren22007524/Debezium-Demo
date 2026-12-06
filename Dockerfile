# 四個後端服務共用這份 Dockerfile，用 build arg 選要打包哪一個：
#   docker build --build-arg SERVICE=service-order -t debezium-demo/order .
# 平常不用手動 build，docker compose up 會自動處理。
FROM gradle:8.13-jdk21 AS build
WORKDIR /workspace
# 先只複製 Gradle 設定，依賴下載可以被 Docker 快取
COPY settings.gradle build.gradle ./
COPY service-order/build.gradle service-order/
COPY service-product/build.gradle service-product/
COPY service-point/build.gradle service-point/
COPY service-gateway/build.gradle service-gateway/
RUN gradle --no-daemon -q dependencies > /dev/null || true
COPY . .
ARG SERVICE
RUN test -n "$SERVICE" || (echo "請用 --build-arg SERVICE=service-xxx 指定服務" && exit 1)
RUN gradle --no-daemon -q :${SERVICE}:bootJar -x test \
 && cp ${SERVICE}/build/libs/*-SNAPSHOT.jar /app.jar

FROM eclipse-temurin:21-jre-alpine
RUN addgroup -S app && adduser -S app -G app
USER app
WORKDIR /app
COPY --from=build /app.jar app.jar
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75 -XX:+UseSerialGC"
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
