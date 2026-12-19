# syntax=docker/dockerfile:1

# Двухстадийная сборка: person-client должен быть заранее опубликован в Nexus.
# Контекст сборки — корень монорепозитория (см. docker-compose.yml и .dockerignore):
#   docker compose build individuals-api

# --- стадия 1: сборка на JDK -------------------------------------------------------------------------------
FROM eclipse-temurin:25-jdk AS build
WORKDIR /workspace

COPY gradle/libs.versions.toml gradle/libs.versions.toml
COPY individuals-api individuals-api

ARG NEXUS_URL
ARG NEXUS_USERNAME=admin
ARG NEXUS_PASSWORD=admin

# Кеш Gradle (дистрибутив wrapper и зависимости) переживает пересборки образа
RUN --mount=type=cache,target=/root/.gradle \
    cd individuals-api && sh ./gradlew --no-daemon --console=plain --refresh-dependencies bootJar

# --- стадия 2: запуск на JRE ----------------------------------------------------------------------------------
FROM eclipse-temurin:25-jre

RUN groupadd --system app && useradd --system --gid app app
WORKDIR /app
COPY --from=build /workspace/individuals-api/build/libs/individuals-api.jar app.jar
USER app

EXPOSE 8081
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/app.jar"]
