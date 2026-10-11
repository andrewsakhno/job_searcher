FROM maven:3.9.5-eclipse-temurin-21 AS build
WORKDIR /app
COPY pom.xml .
RUN --mount=type=cache,target=/root/.m2 mvn dependency:go-offline -q
COPY src ./src
# No `clean`: /app/target is itself a cache mount, so Maven's incremental compiler only recompiles
# files that changed since the last build instead of the whole tree every time. Same reason as the
# ms-playwright cache below: a cache mount's contents don't persist into the image, so the built jar
# is copied out to a normal layer path (/tmp) before the mount is unmounted.
RUN --mount=type=cache,target=/root/.m2 \
    --mount=type=cache,target=/app/target \
    mvn package -DskipTests && cp target/job-searcher-*.jar /tmp/job-searcher.jar

# Install Playwright Chromium in the build stage so it can be copied to the runtime image.
# /root/.cache/ms-playwright is a BuildKit cache mount, so the download is reused across builds
# instead of being re-fetched every time; it's then copied to /ms-playwright (a normal layer path)
# since cache-mount contents don't persist into the image and can't be COPY'd --from=build directly.
RUN --mount=type=cache,target=/root/.m2 \
    --mount=type=cache,target=/root/.cache/ms-playwright \
    mvn exec:java -Dexec.mainClass=com.microsoft.playwright.CLI -Dexec.args="install chromium" -q \
    && cp -r /root/.cache/ms-playwright /ms-playwright

# ──────────────────────────────────────────────────────────────────────────────
# Runtime image: Ubuntu 22.04 (Jammy) — uses glibc, required by Playwright Chromium.
# Alpine was dropped because musl libc is incompatible with Playwright's Chromium binary.
# ──────────────────────────────────────────────────────────────────────────────
FROM eclipse-temurin:21-jre-jammy AS runtime
WORKDIR /app

# System libraries required by headless Chromium (Playwright-recommended set for Ubuntu 22.04),
# plus Python 3 + pip used by the Retrain feature's external training script.
RUN apt-get update && apt-get install -y --no-install-recommends \
    libglib2.0-0 libnss3 libnspr4 libatk1.0-0 libatk-bridge2.0-0 \
    libcups2 libdrm2 libxkbcommon0 libxcomposite1 libxdamage1 \
    libxfixes3 libxrandr2 libgbm1 libasound2 \
    python3 python3-pip \
    && rm -rf /var/lib/apt/lists/*

# LoRA fine-tuning stack for retrain-scripts/retrain.py. Defaults to the CPU-only torch wheel
# (~200MB vs. ~530MB for the CUDA-bundled default — smaller and less likely to time out on a slow
# connection); GPU passthrough is opt-in anyway (see docker-compose.yml). For a CUDA-enabled build,
# override at build time: docker compose build --build-arg TORCH_INDEX_URL=https://download.pytorch.org/whl/cu121
ARG TORCH_INDEX_URL=https://download.pytorch.org/whl/cpu
COPY retrain-scripts/requirements.txt /app/retrain-scripts/requirements.txt
# The BuildKit cache mount persists successfully-downloaded wheels across build attempts/reruns —
# --no-cache-dir is dropped so a wheel fetched on a retried attempt isn't re-downloaded next build.
# pip is upgraded first: jammy's pip 22.0.2 crashes with "assert len(weights) == expected_node_count"
# in its resolver on the current transitive dependency graph (httpcore2 etc.).
RUN --mount=type=cache,target=/root/.cache/pip \
    pip3 install --timeout 120 --retries 10 --upgrade pip \
    && pip3 install -v --timeout 120 --retries 10 --index-url ${TORCH_INDEX_URL} --extra-index-url https://pypi.org/simple torch \
    && pip3 install -v --timeout 120 --retries 10 -r /app/retrain-scripts/requirements.txt

COPY --from=build /tmp/job-searcher.jar app.jar
# Copy the pre-installed Playwright Chromium browser from the build stage
COPY --from=build /ms-playwright /root/.cache/ms-playwright

ENV SPRING_PROFILES_ACTIVE=prod
EXPOSE 8080
ENTRYPOINT ["java", "-Dspring.profiles.active=prod", "-jar", "app.jar"]
