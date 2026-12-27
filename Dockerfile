# syntax=docker/dockerfile:1
FROM maven:3.9.9-eclipse-temurin-21 AS build
WORKDIR /build
COPY .mvn/docker-settings.xml /build/settings.xml
COPY pom.xml ./
COPY src/main/ src/main/
RUN --mount=type=cache,target=/root/.m2 mvn -s settings.xml -B -ntp -Dmaven.test.skip=true package && \
    java -Djarmode=tools -jar target/canteenpay-*.jar extract --layers --launcher --destination /layers

FROM eclipse-temurin:21-jre-jammy
WORKDIR /app
COPY --from=build /layers/dependencies/ ./
COPY --from=build /layers/spring-boot-loader/ ./
COPY --from=build /layers/snapshot-dependencies/ ./
COPY --from=build /layers/application/ ./
USER 10001:10001
ENV SPRING_PROFILES_ACTIVE=cloud
ENTRYPOINT ["java","-Xms48m","-Xmx220m","-Xss512k","-XX:+UseSerialGC","-XX:ActiveProcessorCount=1","-XX:TieredStopAtLevel=1","-XX:MaxDirectMemorySize=32m","-XX:ReservedCodeCacheSize=48m","-XX:+ExitOnOutOfMemoryError","org.springframework.boot.loader.launch.JarLauncher"]
