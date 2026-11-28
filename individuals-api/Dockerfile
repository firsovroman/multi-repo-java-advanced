# Двухстадийная сборка: ничего не нужно собирать руками заранее.
# Контекст сборки — корень монорепозитория (см. docker-compose.yml и .dockerignore):
#   docker build -f individuals-api/Dockerfile -t individuals-api .
# person-client собирается здесь же из контракта person-service и кладётся в Maven Local стадии сборки —
# individuals-api по-прежнему зависит от опубликованного артефакта, а не от исходников (Nexus в образе не нужен).

# --- стадия 1: сборка на JDK -------------------------------------------------------------------------------
FROM eclipse-temurin:25-jdk AS build
WORKDIR /workspace

COPY gradle/libs.versions.toml gradle/libs.versions.toml
COPY person-service/openapi person-service/openapi
COPY person-client person-client
COPY individuals-api individuals-api

# Кеш Gradle (дистрибутив wrapper и зависимости) переживает пересборки образа
RUN --mount=type=cache,target=/root/.gradle \
    cd person-client && sh ./gradlew --no-daemon --console=plain publishToMavenLocal

RUN --mount=type=cache,target=/root/.gradle \
    cd individuals-api && sh ./gradlew --no-daemon --console=plain bootJar

# --- стадия 2: запуск на JRE ----------------------------------------------------------------------------------
FROM eclipse-temurin:25-jre

RUN groupadd --system app && useradd --system --gid app app
WORKDIR /app
COPY --from=build /workspace/individuals-api/build/libs/individuals-api.jar app.jar
USER app

EXPOSE 8081
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/app.jar"]
