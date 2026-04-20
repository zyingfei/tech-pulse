FROM eclipse-temurin:21-jdk-jammy AS build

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
RUN --mount=type=cache,target=/root/.gradle,sharing=locked \
    ./gradlew --no-daemon ${GRADLE_TASK} -x test

FROM eclipse-temurin:21-jre-jammy

ARG SERVICE_DIR

RUN apt-get update \
    && apt-get install -y --no-install-recommends curl ca-certificates \
    && rm -rf /var/lib/apt/lists/*

WORKDIR /app

COPY --from=build /workspace/${SERVICE_DIR}/build/libs/ /tmp/libs/
RUN set -eux; \
    JAR_FILE="$(find /tmp/libs -maxdepth 1 -name '*.jar' ! -name '*plain.jar' -print -quit)"; \
    cp "${JAR_FILE}" /app/app.jar; \
    rm -rf /tmp/libs

ENTRYPOINT ["java", "-jar", "/app/app.jar"]
