# syntax=docker/dockerfile:1

# ---- build stage -------------------------------------------------------------
FROM gradle:8.14-jdk21 AS build
WORKDIR /home/gradle/src
COPY --chown=gradle:gradle . .
RUN gradle bootJar --no-daemon --stacktrace

# ---- runtime stage -----------------------------------------------------------
FROM eclipse-temurin:21-jre-jammy
RUN groupadd --system app && useradd --system --gid app --create-home --home-dir /app app
WORKDIR /app
COPY --from=build /home/gradle/src/build/libs/*.jar /app/app.jar
RUN chown -R app:app /app
USER app
EXPOSE 8080
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/app.jar"]
