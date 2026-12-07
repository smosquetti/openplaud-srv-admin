# syntax=docker/dockerfile:1

# ---- Build stage: compile and produce the executable Spring Boot jar ----
FROM gradle:9.8.1-jdk17 AS build
WORKDIR /build

COPY gradlew settings.gradle.kts build.gradle.kts ./
COPY gradle/ gradle/
COPY src/ src/

RUN chmod +x gradlew && ./gradlew bootJar --no-daemon

# ---- Runtime stage: minimal JRE image with the fat jar ----
FROM eclipse-temurin:17-jre

# Run as a non-root user
RUN useradd -m -u 1001 openplaud
USER openplaud

WORKDIR /app
COPY --from=build /build/build/libs/*.jar app.jar

# API base: http://localhost:8080/api/v1
EXPOSE 8080

ENTRYPOINT ["java", "-jar", "/app/app.jar"]
