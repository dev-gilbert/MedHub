FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /workspace
COPY backend/pom.xml ./pom.xml
COPY backend/src ./src
RUN mvn --batch-mode -DskipTests package

FROM eclipse-temurin:21-jre
WORKDIR /app
RUN apt-get update \
    && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/* \
    && useradd --system --uid 10001 --home-dir /app medhub \
    && mkdir -p /var/lib/medhub/private-exports \
    && chown -R 10001:10001 /var/lib/medhub
COPY --from=build /workspace/target/medhub-api-0.1.0-SNAPSHOT.jar /app/medhub.jar
USER 10001
EXPOSE 8080 9090
ENTRYPOINT ["java","-XX:MaxRAMPercentage=75.0","-jar","/app/medhub.jar"]
