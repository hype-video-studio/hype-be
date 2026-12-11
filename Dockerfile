FROM eclipse-temurin:25-jdk-noble AS build
WORKDIR /workspace
COPY gradlew build.gradle settings.gradle ./
COPY gradle ./gradle
COPY src ./src
ARG SOURCE_REVISION
RUN if [ -n "$SOURCE_REVISION" ]; then \
        printf '%s\n' "$SOURCE_REVISION" | grep -Eq '^[0-9a-f]{40}$' \
        && mkdir -p src/main/resources/static \
        && printf '{"revision":"%s"}\n' "$SOURCE_REVISION" > src/main/resources/static/release.json; \
    fi \
    && ./gradlew --no-daemon bootJar

FROM eclipse-temurin:25-jre-noble
ARG SOURCE_REVISION
LABEL org.opencontainers.image.revision="$SOURCE_REVISION"
RUN apt-get update \
    && apt-get install --yes --no-install-recommends curl ffmpeg fontconfig fonts-noto-cjk \
    && rm -rf /var/lib/apt/lists/*
WORKDIR /app
ENV SPRING_PROFILES_ACTIVE=production
COPY --from=build /workspace/build/libs/*.jar app.jar
RUN mkdir -p /app/build/studio-media && chown 10001:10001 /app/build/studio-media
USER 10001:10001
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]
