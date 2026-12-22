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

FROM ubuntu:24.04 AS editor
RUN apt-get update && apt-get install --yes --no-install-recommends python3-venv ca-certificates \
    && mkdir -p /opt/hype-editor
COPY tools/editor/prepare.py tools/editor/supertonic.json /tmp/editor/
RUN python3 /tmp/editor/prepare.py && chmod -R a+rX /opt/hype-editor

FROM eclipse-temurin:25-jre-noble
ARG SOURCE_REVISION
LABEL org.opencontainers.image.revision="$SOURCE_REVISION"
RUN apt-get update \
    && apt-get install --yes --no-install-recommends curl ffmpeg fontconfig fonts-noto-cjk python3 libgomp1 libsndfile1 \
    && rm -rf /var/lib/apt/lists/*
WORKDIR /app
ENV SPRING_PROFILES_ACTIVE=production
COPY --from=editor /opt/hype-editor /opt/hype-editor
COPY tools/editor/editor.py tools/editor/editor.py
COPY --from=build /workspace/build/libs/*.jar app.jar
RUN chmod 0444 tools/editor/editor.py \
    && mkdir -p /app/build/studio-media && chown 10001:10001 /app/build/studio-media
USER 10001:10001
RUN test -r tools/editor/editor.py && /opt/hype-editor/venv/bin/python -I -B -c \
    'import ctranslate2, cv2, onnxruntime, sentencepiece, soundfile, supertonic'
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]
