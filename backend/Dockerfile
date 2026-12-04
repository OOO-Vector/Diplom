FROM eclipse-temurin:21-jre@sha256:6685f53f44eb3e4878625c6995e05384066e9d400df2eb18fcc7888740492ec7
WORKDIR /app
COPY build/libs/orchestrator-0.0.1-SNAPSHOT.jar /app/orchestrator.jar
USER 10001:10001
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/orchestrator.jar"]
