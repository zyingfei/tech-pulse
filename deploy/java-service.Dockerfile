FROM eclipse-temurin:21-jdk-jammy AS build

# Proxy awareness — docker auto-injects these build-args from ~/.docker/config.json
# proxies.default; declaring the ARGs makes them reach apt-get / curl inside RUN.
# No-op when HTTPS_PROXY is empty.
ARG HTTP_PROXY
ARG HTTPS_PROXY
ARG NO_PROXY
ENV HTTP_PROXY=$HTTP_PROXY HTTPS_PROXY=$HTTPS_PROXY NO_PROXY=$NO_PROXY
ENV http_proxy=$HTTP_PROXY https_proxy=$HTTPS_PROXY no_proxy=$NO_PROXY

ARG SERVICE_DIR
ARG GRADLE_TASK

WORKDIR /workspace

# Layer 1: Gradle wrapper + project config — changes rarely
COPY gradlew gradlew
COPY gradle gradle
COPY gradle.properties gradle.properties
COPY build.gradle.kts build.gradle.kts
COPY settings.gradle.kts settings.gradle.kts

RUN chmod +x gradlew

# Layer 2: Shared modules — bust only when proto/starter change
COPY proto proto
COPY techpulse-starter techpulse-starter

# Layer 3: All service build scripts (no source) — bust when any build.gradle changes
#   Lets Gradle resolve dependency metadata without pulling all service source.
COPY services services

ENV GRADLE_OPTS="-Xmx768m -Xms256m"

# Layer 4: Build — ~/.gradle is a BuildKit cache volume, persists across builds.
#   Gradle wrapper zip + resolved jars are cached here, so no re-download.
#
#   Java's HttpURLConnection (used by the Gradle wrapper and Maven Central
#   resolver) ignores HTTPS_PROXY env vars and requires JVM system properties.
#   When $HTTPS_PROXY is set, parse host/port out of it and inject via
#   GRADLE_OPTS. No-op for direct-internet builds.
RUN --mount=type=cache,target=/root/.gradle,sharing=locked \
    set -eu; \
    if [ -n "${HTTPS_PROXY:-}" ]; then \
      PH=$(printf "%s" "$HTTPS_PROXY" | sed -E "s|^https?://||; s|:.*||; s|/.*||"); \
      PP=$(printf "%s" "$HTTPS_PROXY" | sed -E "s|^https?://||; s|^[^:]*:||; s|/.*||"); \
      export GRADLE_OPTS="${GRADLE_OPTS:-} -Dhttp.proxyHost=$PH -Dhttp.proxyPort=$PP -Dhttps.proxyHost=$PH -Dhttps.proxyPort=$PP -Dhttp.nonProxyHosts=localhost|127.0.0.1"; \
    fi; \
    ./gradlew --no-daemon ${GRADLE_TASK} -x test

FROM eclipse-temurin:21-jre-jammy

ARG HTTP_PROXY
ARG HTTPS_PROXY
ARG NO_PROXY
ENV HTTP_PROXY=$HTTP_PROXY HTTPS_PROXY=$HTTPS_PROXY NO_PROXY=$NO_PROXY
ENV http_proxy=$HTTP_PROXY https_proxy=$HTTPS_PROXY no_proxy=$NO_PROXY

ARG SERVICE_DIR

RUN apt-get update \
    && apt-get install -y --no-install-recommends curl ca-certificates \
    && rm -rf /var/lib/apt/lists/*

WORKDIR /app

# OpenTelemetry Java agent — wired in via JAVA_TOOL_OPTIONS on each k3s
# deployment. Baking it into the image (rather than an initContainer) keeps
# the manifest identical for every service. Pinned to avoid surprise drift.
ARG OTEL_JAVAAGENT_VERSION=2.10.0
RUN curl -fsSL -o /app/opentelemetry-javaagent.jar \
    "https://github.com/open-telemetry/opentelemetry-java-instrumentation/releases/download/v${OTEL_JAVAAGENT_VERSION}/opentelemetry-javaagent.jar"

COPY --from=build /workspace/${SERVICE_DIR}/build/libs/ /tmp/libs/
RUN set -eux; \
    JAR_FILE="$(find /tmp/libs -maxdepth 1 -name '*.jar' ! -name '*plain.jar' -print -quit)"; \
    cp "${JAR_FILE}" /app/app.jar; \
    rm -rf /tmp/libs

ENTRYPOINT ["java", "-jar", "/app/app.jar"]
