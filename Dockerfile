# syntax=docker/dockerfile:1.7
FROM eclipse-temurin:25-jdk AS build
WORKDIR /src
COPY gradlew settings.gradle.kts build.gradle.kts ./
COPY gradle gradle
RUN ./gradlew --no-daemon dependencies > /dev/null
COPY src src
COPY config config
RUN ./gradlew --no-daemon bootJar -x test

FROM eclipse-temurin:25-jre
RUN useradd --system --uid 10001 gridbridge
WORKDIR /app
COPY --from=build /src/build/libs/grid-dispatch-bridge-*.jar app.jar
USER 10001
EXPOSE 8080
# IEC 104 is a long-lived TCP client connection per plant; virtual threads carry the reads.
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/app.jar"]
