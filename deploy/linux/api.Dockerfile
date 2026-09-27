# Private build only. This Dockerfile and build context are NOT in the customer bundle.
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /build
COPY pom.xml ./
RUN mvn -B -q dependency:go-offline
COPY src/main ./src/main
RUN mvn -B -q -Dmaven.test.skip=true package

FROM eclipse-temurin:21-jre
RUN apt-get update && apt-get install -y --no-install-recommends wget tar \
    && rm -rf /var/lib/apt/lists/* \
    && groupadd --gid 10001 scenara \
    && useradd --system --uid 10001 --gid 10001 --home /data/home scenara \
    && mkdir -p /app /data/vault /data/tmp /data/home /data/work /data/key-manifests /data/jdbc-drivers \
    && chown -R 10001:10001 /data
COPY --from=build /build/target/forgetdm-1.0.0.jar /app/app.jar
USER 10001:10001
WORKDIR /data/work
EXPOSE 8088 8090
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
