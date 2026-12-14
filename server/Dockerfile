FROM python:3.12-slim
WORKDIR /app
COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt
COPY app.py auth.py safety.py pictures.py speech.py workflow.json ./
# Speech model files are downloaded once into the /models volume.
ENV SKETCHER_MODELS=/models HF_HOME=/models/hf HF_HUB_DISABLE_TELEMETRY=1
# A fresh named volume copies this folder's owner, so the service can write it.
RUN mkdir -p /models && chown 65534:65534 /models
USER 65534:65534
CMD ["uvicorn", "app:create_app", "--factory", "--host", "0.0.0.0", "--port", "8000", "--workers", "1", "--no-access-log", "--no-proxy-headers"]
