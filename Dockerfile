# syntax=docker/dockerfile:1

FROM node:24-alpine AS web
WORKDIR /web
COPY web/package.json web/package-lock.json ./
RUN npm ci --no-audit --no-fund
COPY web/ ./
RUN npm run build

FROM eclipse-temurin:21-jdk AS build
WORKDIR /src
COPY .mvn .mvn
COPY mvnw pom.xml ./
COPY engine engine
COPY tape tape
COPY service service
COPY notifier notifier
COPY bench/pom.xml bench/pom.xml
COPY --from=web /web/dist/web/browser service/src/main/resources/static
RUN --mount=type=cache,target=/root/.m2 ./mvnw -B -ntp -q -DskipTests -pl service,notifier -am package

# Applies the messaging module to LocalStack. The provider is downloaded at build time.
FROM hashicorp/terraform:1.14 AS local-infra
COPY infra/messaging /infra/messaging
COPY infra/local /infra/local
COPY --from=build /src/notifier/target/notifier.jar /infra/notifier.jar
WORKDIR /infra/local
RUN terraform init -input=false
ENTRYPOINT ["terraform", "apply", "-auto-approve", "-input=false", "-no-color", "-state=/state/terraform.tfstate", "-var=notifier_jar=/infra/notifier.jar"]

FROM eclipse-temurin:21-jre AS app
RUN useradd --system --uid 10001 crossline
USER crossline
WORKDIR /app
COPY --from=build /src/service/target/service-1.0.0-app.jar app.jar
EXPOSE 8080
HEALTHCHECK --interval=5s --timeout=3s --start-period=60s --retries=20 \
  CMD ["bash", "-c", "exec 3<>/dev/tcp/localhost/8080 && printf 'GET /actuator/health/readiness HTTP/1.0\\r\\n\\r\\n' >&3 && grep -q '\"UP\"' <&3"]
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=60", "-jar", "app.jar"]
