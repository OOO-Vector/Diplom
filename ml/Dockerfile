FROM python:3.13-slim-trixie@sha256:168d3a5d10f2152f8e8d77b6843ac82c22a846cfefeef7afdf9aa630404e82a7 AS patched-os
RUN apt-get update \
    && apt-get install -y --no-install-recommends --only-upgrade libc6 libc-bin libzstd1 libssl3t64 openssl openssl-provider-legacy \
    && for package in libc6 libc-bin; do \
        dpkg --compare-versions "$(dpkg-query -W -f='${Version}' "$package")" ge 2.41-12+deb13u6 || exit 1; \
    done \
    && dpkg --compare-versions "$(dpkg-query -W -f='${Version}' libssl3t64)" ge 3.5.10-1~deb13u1 \
    && rm -rf /var/lib/apt/lists/*

FROM patched-os AS base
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
# The inference process does not mount filesystems. Remove the separate
# mount package only when dpkg can do so without changing other packages.
RUN if dpkg --no-act --purge mount; then dpkg --purge mount; fi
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
