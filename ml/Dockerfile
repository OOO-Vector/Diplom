FROM python:3.13-slim-trixie@sha256:168d3a5d10f2152f8e8d77b6843ac82c22a846cfefeef7afdf9aa630404e82a7 AS patched-os
RUN apt-get update \
    && apt-get install -y --no-install-recommends --only-upgrade libc6 libc-bin libzstd1 libssl3t64 openssl openssl-provider-legacy \
    && for package in libc6 libc-bin; do \
        dpkg --compare-versions "$(dpkg-query -W -f='${Version}' "$package")" ge 2.41-12+deb13u6 || exit 1; \
    done \
    && dpkg --compare-versions "$(dpkg-query -W -f='${Version}' libssl3t64)" ge 3.5.10-1~deb13u1 \
    && rm -rf /var/lib/apt/lists/*

FROM patched-os AS native-packages
COPY security/trixie-native /native-build
RUN bash /native-build/build-packages.sh /native-build

FROM patched-os AS native-os
# Remove the existing, unused mount package before upgrading its version-locked
# sibling libraries. The rest of the native package installation is removal-free.
RUN --mount=type=bind,from=native-packages,source=/out,target=/native,readonly \
    set -eu; \
    (cd /native/packages && sha256sum --check /native/provenance/packages.sha256); \
    dpkg --no-act --purge mount; \
    dpkg --purge mount; \
    apt-get update; \
    apt-get -s install --no-install-recommends /native/packages/*.deb > /tmp/native-install-plan; \
    cat /tmp/native-install-plan; \
    if grep -q '^Remv ' /tmp/native-install-plan; then exit 1; fi; \
    apt-get install -y --no-remove --no-install-recommends /native/packages/*.deb; \
    apt-get check; \
    mkdir -p /usr/share/teamai-native; \
    cp /native/provenance/* /tmp/native-install-plan /usr/share/teamai-native/; \
    rm /tmp/native-install-plan; \
    rm -rf /var/lib/apt/lists/*

FROM native-os AS base
WORKDIR /app
ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1 OMP_NUM_THREADS=1 MKL_NUM_THREADS=1 OPENBLAS_NUM_THREADS=1
COPY requirements.lock .
RUN python -m pip install --no-cache-dir --only-binary=:all: -r requirements.lock && python -m pip check
COPY model/model.onnx model/model_config.json ./model/
COPY preprocessing ./preprocessing/
COPY artifact-manifest.json app.py runtime.py model_identity.py prefetch_nli.py import_frozen.py ./
COPY contracts ./contracts/

FROM base AS test
COPY requirements-test.lock .
RUN python -m pip install --no-cache-dir --only-binary=:all: -r requirements-test.lock && python -m pip check
COPY tests ./tests/
CMD ["python", "-m", "pytest", "--cov=app", "--cov=runtime", "--cov=model_identity", "--cov=preprocessing", "--cov-report=term-missing", "--cov-fail-under=70"]

FROM base AS runtime
COPY requirements-torch.lock .
RUN python -m pip install --no-cache-dir --only-binary=:all: -r requirements-torch.lock \
    && python -m pip install --no-cache-dir --only-binary=:all: --no-deps --index-url https://download.pytorch.org/whl/cpu torch==2.14.1+cpu \
    && python -m pip check \
    && useradd --uid 10001 --create-home mluser \
    && mkdir -p /cache/huggingface \
    && chown -R 10001:10001 /cache \
    && python -m pip uninstall --yes pip \
    && rm -rf /usr/local/lib/python3.13/ensurepip/_bundled
# Keep the essential Debian packages and their inventory. The service does not
# inspect terminal descriptions or enter Linux namespaces.
RUN set -eu; \
    for tool in /usr/bin/infocmp /usr/bin/nsenter; do \
        dpkg-divert --local --add --rename --divert "$tool.distrib" "$tool"; \
        rm "$tool.distrib"; \
    done
ENV HF_HOME=/cache/huggingface HF_HUB_OFFLINE=1 TRANSFORMERS_OFFLINE=1
USER 10001
EXPOSE 8000
CMD ["python", "-m", "uvicorn", "app:app", "--host", "0.0.0.0", "--port", "8000", "--no-access-log", "--limit-concurrency", "16"]
