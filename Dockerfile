FROM eclipse-temurin:21-jdk-jammy AS build

WORKDIR /workspace
COPY gradlew settings.gradle.kts build.gradle.kts ./
COPY gradle/ gradle/
COPY contracts/ contracts/
COPY backend/ backend/
RUN sh ./gradlew --no-daemon :backend:server:installDist

FROM eclipse-temurin:21-jre-jammy

WORKDIR /app
COPY --from=build --chown=10001:10001 /workspace/backend/server/build/install/server/ ./
USER 10001:10001
EXPOSE 8080
ENTRYPOINT ["/app/bin/server"]
