# CONTINUUM backend image. Build: docker build -t continuum-api .
# The image holds no configuration and no secret; everything comes from the environment at run time.
FROM maven:3.9-eclipse-temurin-21 AS build
# Bounded build memory: the reviewer-demo host has 4 GiB and builds one image at a time.
ENV MAVEN_OPTS="-Xmx768m -XX:+UseSerialGC"
WORKDIR /src
COPY pom.xml .
RUN mvn -B -q dependency:go-offline
COPY src ./src
RUN mvn -B -q -DskipTests -Dspotbugs.skip=true -Dspotless.check.skip=true package

FROM eclipse-temurin:21-jre-alpine
ARG CONTINUUM_REVISION=local
LABEL org.opencontainers.image.revision=$CONTINUUM_REVISION       org.opencontainers.image.title="CONTINUUM API"
ENV CONTINUUM_REVISION=$CONTINUUM_REVISION
# Pick up fixed OS packages published since the base image was built (Trivy found fixable HIGH in busybox and openssl).
RUN apk upgrade --no-cache && addgroup -S continuum && adduser -S continuum -G continuum
WORKDIR /app
COPY --from=build /src/target/continuum-*.jar /app/continuum.jar
USER continuum
EXPOSE 8080
HEALTHCHECK --interval=30s --timeout=5s --start-period=120s --retries=3 \
  CMD wget -qO- http://127.0.0.1:8080/actuator/health/readiness || exit 1
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=70", "-jar", "/app/continuum.jar"]
