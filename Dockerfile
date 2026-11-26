ARG TEMURIN_RELEASE=https://github.com/adoptium/temurin27-binaries/releases/download/jdk-27.0.1.1%2B4

FROM scratch AS arm64-jdk
ARG TEMURIN_RELEASE
ADD --checksum=sha256:fc6986815165fc9506eb6a01ace00942f5c91c993102355ab01cea3e2de9736d ${TEMURIN_RELEASE}/OpenJDK27U-jdk_aarch64_linux_hotspot_27.0.1.1_4.tar.gz /temurin.tar.gz

FROM scratch AS arm64-jre
ARG TEMURIN_RELEASE
ADD --checksum=sha256:335431b750ed364047db057a5ff6a79bc65172f760c3e28af2bedd636eafa77a ${TEMURIN_RELEASE}/OpenJDK27U-jre_aarch64_linux_hotspot_27.0.1.1_4.tar.gz /temurin.tar.gz

FROM eclipse-temurin:27-jdk@sha256:f67511a7888677dbc4fb64ee6f17f9237c24d2b110f65a61716a3b516b6b3fa8 AS jdk-base
RUN apt-get update && apt-get install -y --no-install-recommends unzip && rm -rf /var/lib/apt/lists/*
FROM jdk-base AS jdk-amd64
FROM jdk-base AS jdk-ppc64le
FROM jdk-base AS jdk-s390x
FROM jdk-base AS jdk-arm64
# The pinned multi-platform image still ships the October patch on arm64.
RUN --mount=type=bind,from=arm64-jdk,source=/temurin.tar.gz,target=/tmp/temurin-arm64.tar.gz \
    rm -rf "$JAVA_HOME" && mkdir -p "$JAVA_HOME" && \
    tar -xzf /tmp/temurin-arm64.tar.gz --strip-components=1 -C "$JAVA_HOME"
ENV JAVA_VERSION=jdk-27.0.1.1+4

FROM jdk-${TARGETARCH} AS build
WORKDIR /build
COPY .mvn .mvn
COPY mvnw pom.xml ./
COPY src/main src/main
COPY LICENSE NOTICE THIRD_PARTY_NOTICES.md ./
COPY licenses licenses
COPY docs/runtime-licenses.json docs/provenance.md docs/
RUN --mount=type=cache,target=/root/.m2,sharing=locked ./mvnw -B -Dmaven.test.skip=true package

FROM alpine@sha256:f59abe656b692d901e184be3445e084786602108599d2a51d229c0f5a48c71bf AS probe
RUN apk --no-cache upgrade && apk --no-cache add python3 ca-certificates
LABEL org.opencontainers.image.source="https://github.com/opensoft-ge/OpenService" org.opencontainers.image.licenses="Apache-2.0" org.opencontainers.image.version="0.2.0-beta.1"
WORKDIR /app
COPY scripts/service-probe.py LICENSE NOTICE /app/
USER 10001:10001
ENTRYPOINT ["python3", "/app/service-probe.py"]

FROM eclipse-temurin:27-jre@sha256:8f8cfda6393f63a029dbe83ceda4c19a31d268184662e96d9641f57afdaf870b AS jre-base
# OpenService launches Java directly; the inherited Go service manager is unused.
RUN apt-get update && apt-get upgrade -y && apt-get install -y --no-install-recommends curl && rm -f /usr/bin/pebble && rm -rf /var/lib/apt/lists/*
FROM jre-base AS jre-amd64
FROM jre-base AS jre-ppc64le
FROM jre-base AS jre-s390x
FROM jre-base AS jre-arm64
# The pinned multi-platform image still ships the October patch on arm64.
RUN --mount=type=bind,from=arm64-jre,source=/temurin.tar.gz,target=/tmp/temurin-arm64.tar.gz \
    rm -rf "$JAVA_HOME" && mkdir -p "$JAVA_HOME" && \
    tar -xzf /tmp/temurin-arm64.tar.gz --strip-components=1 -C "$JAVA_HOME"
ENV JAVA_VERSION=jdk-27.0.1.1+4

FROM jre-${TARGETARCH} AS runtime
RUN mkdir -p /app /data && chown -R 10001:10001 /app /data
WORKDIR /app
COPY --from=build /build/target/openservice-0.2.0-beta.1.jar /app/app.jar
LABEL org.opencontainers.image.source="https://github.com/opensoft-ge/OpenService" org.opencontainers.image.licenses="Apache-2.0" org.opencontainers.image.version="0.2.0-beta.1"
USER 10001:10001
ENV STARTER_DESK=true
ENV DATABASE_URL=sqlite:////data/openservice.db
EXPOSE 8080
HEALTHCHECK --interval=10s --timeout=5s --retries=10 CMD curl --fail --silent http://localhost:8080/readyz || exit 1
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
