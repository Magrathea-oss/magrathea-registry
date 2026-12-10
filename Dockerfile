# -----------------------------------------------------------------------------
# Magrathea Registry — multi-stage container build.
#
# The registry is package-manager-agnostic; this image is only the WebFlux 3.x
# HTTP runtime (composition root + API adapter + infrastructure). YAML profile
# behavior is loaded at runtime, not baked into the image.
# -----------------------------------------------------------------------------

# Stage 1: build the executable Spring Boot jar.
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /workspace
COPY . .
RUN mvn --no-transfer-progress -q package -pl bootstrap-application -am -DskipTests

# Stage 2: Java 21 runtime plus the native tools required by server-managed
# Pacman publication. The signer still requires an externally mounted keyring.
FROM archlinux:base AS runtime
RUN pacman -Syu --noconfirm jre21-openjdk-headless pacman-contrib gnupg \
    && pacman -Scc --noconfirm \
    && command -v java \
    && command -v repo-add \
    && command -v gpg \
    && java --version 2>&1 | grep -q '21'
WORKDIR /opt/magrathea-registry
COPY --from=build /workspace/bootstrap-application/target/bootstrap-application-*-executable.jar /opt/magrathea-registry/application.jar
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/opt/magrathea-registry/application.jar"]
