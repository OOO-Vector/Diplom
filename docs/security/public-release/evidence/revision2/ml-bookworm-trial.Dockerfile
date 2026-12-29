FROM python:3.13.18-slim-bookworm@sha256:f0fa218d5b06f9b9235024fa061cde2cb141f726de52134471053d2d9b5324a3 AS patched-os
RUN apt-get update && apt-get upgrade -y && rm -rf /var/lib/apt/lists/*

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
    && chown -R 10001:10001 /cache \
    && python -m pip uninstall --yes pip \
    && rm -rf /usr/local/lib/python3.13/ensurepip/_bundled
ENV HF_HOME=/cache/huggingface HF_HUB_OFFLINE=1 TRANSFORMERS_OFFLINE=1
USER 10001
EXPOSE 8000
CMD ["python", "-m", "uvicorn", "app:app", "--host", "0.0.0.0", "--port", "8000", "--no-access-log", "--limit-concurrency", "16"]
