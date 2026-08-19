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

# Stage 2: minimal JRE runtime.
FROM eclipse-temurin:21-jre
WORKDIR /opt/magrathea-registry
COPY --from=build /workspace/bootstrap-application/target/bootstrap-application-*-executable.jar /opt/magrathea-registry/application.jar
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/opt/magrathea-registry/application.jar"]
