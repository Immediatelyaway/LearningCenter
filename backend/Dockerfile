FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /build
COPY pom.xml .
COPY src ./src
RUN --mount=type=cache,target=/root/.m2/repository \
    mvn -B -ntp -Dmaven.resolver.transport=wagon package -DskipTests

FROM eclipse-temurin:21-jre-alpine
RUN apk add --no-cache ffmpeg curl \
    && ffprobe -version >/dev/null \
    && addgroup -S -g 10001 lingua && adduser -S -u 10001 -G lingua lingua \
    && mkdir -p /app/data && chown -R lingua:lingua /app
RUN apk add --no-cache tesseract-ocr tesseract-ocr-data-eng tesseract-ocr-data-chi_sim
WORKDIR /app
COPY --from=build /build/target/workspace-0.1.0.jar /app/workspace.jar
USER lingua
ENTRYPOINT ["java", "-jar", "/app/workspace.jar"]
