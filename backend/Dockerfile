# syntax=docker/dockerfile:1.7
FROM public.ecr.aws/docker/library/maven:3.9-eclipse-temurin-21 AS build
WORKDIR /workspace
COPY backend/pom.xml ./pom.xml
COPY backend/src ./src
# Keep dependency downloads between BuildKit builds and retry transient Maven Central throttling.
RUN --mount=type=cache,target=/root/.m2/repository \
    for attempt in 1 2 3 4 5; do \
      mvn --batch-mode -Dmaven.wagon.http.retryHandler.count=5 -DskipTests package && exit 0; \
      result=$?; \
      if [ "$attempt" -eq 5 ]; then exit "$result"; fi; \
      sleep $((attempt * 10)); \
    done

FROM public.ecr.aws/docker/library/eclipse-temurin:21-jre-noble AS runtime-base
WORKDIR /app
RUN for attempt in 1 2 3 4 5; do \
      apt-get -o Acquire::Retries=5 update && break; \
      if [ "$attempt" -eq 5 ]; then exit 1; fi; \
      sleep $((attempt * 10)); \
    done \
    && apt-get -o Acquire::Retries=5 install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/* \
    && useradd --system --uid 10001 --home-dir /app medhub \
    && mkdir -p /var/lib/medhub/private-exports \
    && chown -R 10001:10001 /var/lib/medhub
# CI packages and tests the JAR on the runner, then builds this target.
FROM runtime-base AS ci
COPY backend/target/medhub-api-0.1.0-SNAPSHOT.jar /app/medhub.jar
USER 10001
EXPOSE 8080 9090
ENTRYPOINT ["java","-XX:MaxRAMPercentage=75.0","-jar","/app/medhub.jar"]

# Default target remains a self-contained build for local and production use.
FROM runtime-base AS runtime
COPY --from=build /workspace/target/medhub-api-0.1.0-SNAPSHOT.jar /app/medhub.jar
USER 10001
EXPOSE 8080 9090
ENTRYPOINT ["java","-XX:MaxRAMPercentage=75.0","-jar","/app/medhub.jar"]
