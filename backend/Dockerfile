FROM eclipse-temurin:21-jre@sha256:6685f53f44eb3e4878625c6995e05384066e9d400df2eb18fcc7888740492ec7
RUN apt-get update \
    && apt-get install -y --no-install-recommends --only-upgrade \
        libc6 libc-bin libc-gconv-modules-extra locales login.defs passwd \
    && for package in libc6 libc-bin libc-gconv-modules-extra locales; do \
        dpkg --compare-versions "$(dpkg-query -W -f='${Version}' "$package")" ge 2.43-2ubuntu2.8 || exit 1; \
    done \
    && for package in login.defs passwd; do \
        dpkg --compare-versions "$(dpkg-query -W -f='${Version}' "$package")" ge '1:4.17.4-2ubuntu3.2' || exit 1; \
    done \
    && rm -rf /var/lib/apt/lists/*
# The image starts Java directly. Pebble is an unused, unpackaged base-image service manager.
RUN if dpkg-query -S /usr/bin/pebble >/dev/null 2>&1; then \
        echo 'Unexpected package owns /usr/bin/pebble' >&2; exit 1; \
    fi \
    && rm -f /usr/bin/pebble
WORKDIR /app
COPY build/libs/orchestrator-0.0.1-SNAPSHOT.jar /app/orchestrator.jar
USER 10001:10001
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/orchestrator.jar"]
