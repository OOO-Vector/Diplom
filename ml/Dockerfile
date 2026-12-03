FROM python:3.13-slim-bookworm@sha256:f0fa218d5b06f9b9235024fa061cde2cb141f726de52134471053d2d9b5324a3 AS patched-os
RUN apt-get update \
    && apt-get install -y --no-install-recommends --only-upgrade libpam0g libpam-modules libpam-modules-bin libpam-runtime libzstd1 zlib1g \
    && dpkg --compare-versions "$(dpkg-query -W -f='${Version}' libpam0g)" ge 1.5.2-6+deb12u3 \
    && dpkg --compare-versions "$(dpkg-query -W -f='${Version}' libzstd1)" ge 1.5.4+dfsg2-5+deb12u1 \
    && dpkg --compare-versions "$(dpkg-query -W -f='${Version}' zlib1g)" ge 1:1.2.13.dfsg-1+deb12u1 \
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
RUN python -m pip install --no-cache-dir --only-binary=:all: -r requirements-torch.lock \
    && python -m pip install --no-cache-dir --only-binary=:all: --no-deps --index-url https://download.pytorch.org/whl/cpu torch==2.14.1+cpu \
    && python -m pip check \
    && useradd --uid 10001 --create-home mluser \
    && mkdir -p /cache/huggingface \
    && chown -R 10001:10001 /cache
ENV HF_HOME=/cache/huggingface HF_HUB_OFFLINE=1 TRANSFORMERS_OFFLINE=1
USER 10001
EXPOSE 8000
CMD ["python", "-m", "uvicorn", "app:app", "--host", "0.0.0.0", "--port", "8000", "--no-access-log", "--limit-concurrency", "16"]
