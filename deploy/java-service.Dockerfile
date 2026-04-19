FROM eclipse-temurin:21-jdk-jammy AS build

ARG SERVICE_DIR
ARG GRADLE_TASK

WORKDIR /workspace

COPY gradlew gradlew
COPY gradle gradle
COPY gradle.properties gradle.properties
COPY build.gradle.kts build.gradle.kts
COPY settings.gradle.kts settings.gradle.kts
COPY proto proto
COPY techpulse-starter techpulse-starter
COPY services services

ENV GRADLE_OPTS="-Xmx768m -Xms256m"

RUN chmod +x gradlew \
    && ./gradlew --no-daemon ${GRADLE_TASK} -x test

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
