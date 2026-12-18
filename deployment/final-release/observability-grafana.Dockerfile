# syntax=docker/dockerfile:1
FROM grafana/grafana:13.4.0@sha256:39ea0b320e028714b493a24fe8b3fc6223bbced72c3af22016fa485e74c0d2f5
USER root
RUN apk upgrade --no-cache busybox busybox-binsh ssl_client libcrypto3 libssl3 \
    && for package in busybox busybox-binsh ssl_client libcrypto3 libssl3; do \
        minimum=1.37.0-r33; \
        case "$package" in libcrypto3|libssl3) minimum=3.5.10-r0 ;; esac; \
        installed="$(apk info -v "$package" | sed "s/^$package-//")"; \
        test -n "$installed" && test "$(apk version -t "$installed" "$minimum")" != '<' || exit 1; \
        printf '%s %s\n' "$package" "$installed"; \
    done
USER 472
