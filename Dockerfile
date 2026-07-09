FROM maven:3.9.5-eclipse-temurin-21 AS build
WORKDIR /app
COPY pom.xml .
RUN --mount=type=cache,target=/root/.m2 mvn dependency:go-offline -q
COPY src ./src
RUN --mount=type=cache,target=/root/.m2 mvn clean package -DskipTests

# Install Playwright Chromium in the build stage so it can be copied to the runtime image.
# The browser is downloaded to /root/.cache/ms-playwright (not inside the Maven cache mount).
RUN --mount=type=cache,target=/root/.m2 \
    mvn exec:java -Dexec.mainClass=com.microsoft.playwright.CLI -Dexec.args="install chromium" -q

# ──────────────────────────────────────────────────────────────────────────────
# Runtime image: Ubuntu 22.04 (Jammy) — uses glibc, required by Playwright Chromium.
# Alpine was dropped because musl libc is incompatible with Playwright's Chromium binary.
# ──────────────────────────────────────────────────────────────────────────────
FROM eclipse-temurin:21-jre-jammy AS runtime
WORKDIR /app

# System libraries required by headless Chromium (Playwright-recommended set for Ubuntu 22.04)
RUN apt-get update && apt-get install -y --no-install-recommends \
    libglib2.0-0 libnss3 libnspr4 libatk1.0-0 libatk-bridge2.0-0 \
    libcups2 libdrm2 libxkbcommon0 libxcomposite1 libxdamage1 \
    libxfixes3 libxrandr2 libgbm1 libasound2 \
    && rm -rf /var/lib/apt/lists/*

COPY --from=build /app/target/job-searcher-*.jar app.jar
# Copy the pre-installed Playwright Chromium browser from the build stage
COPY --from=build /root/.cache/ms-playwright /root/.cache/ms-playwright

ENV SPRING_PROFILES_ACTIVE=prod
EXPOSE 8080
ENTRYPOINT ["java", "-Dspring.profiles.active=prod", "-jar", "app.jar"]
