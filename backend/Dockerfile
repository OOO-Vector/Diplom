FROM eclipse-temurin:21-jre@sha256:6685f53f44eb3e4878625c6995e05384066e9d400df2eb18fcc7888740492ec7
RUN apt-get update \
    && apt-get install -y --no-install-recommends --only-upgrade libc6 libc-bin libc-gconv-modules-extra locales \
    && for package in libc6 libc-bin libc-gconv-modules-extra locales; do \
        dpkg --compare-versions "$(dpkg-query -W -f='${Version}' "$package")" ge 2.43-2ubuntu2.8 || exit 1; \
    done \
    && rm -rf /var/lib/apt/lists/*
WORKDIR /app
COPY build/libs/orchestrator-0.0.1-SNAPSHOT.jar /app/orchestrator.jar
USER 10001:10001
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/orchestrator.jar"]
