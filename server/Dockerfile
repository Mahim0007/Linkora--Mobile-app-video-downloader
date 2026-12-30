FROM python:3.12-slim

# ffmpeg is required for merging video+audio and MP3 extraction.
RUN apt-get update \
    && apt-get install -y --no-install-recommends ffmpeg curl \
    && rm -rf /var/lib/apt/lists/*

WORKDIR /srv/linkora
COPY requirements.txt .
RUN pip install --no-cache-dir --upgrade pip && pip install --no-cache-dir -r requirements.txt

COPY app ./app

# Run unprivileged; downloads live in a writable volume.
RUN useradd --create-home --uid 10001 linkora \
    && mkdir -p /srv/linkora/downloads \
    && chown -R linkora:linkora /srv/linkora
USER linkora

ENV LINKORA_ENV=production \
    LINKORA_DOWNLOAD_DIR=/srv/linkora/downloads \
    LINKORA_SQLITE_PATH=/srv/linkora/linkora.db \
    PYTHONUNBUFFERED=1

EXPOSE 8000
HEALTHCHECK --interval=30s --timeout=5s --retries=3 \
    CMD curl -fsS http://127.0.0.1:8000/health || exit 1

# One worker: job/rate-limit state is in-process. Scale by moving that
# state to Redis/Postgres first (see README), then raise --workers.
CMD ["uvicorn", "app.main:app", "--host", "0.0.0.0", "--port", "8000", "--workers", "1"]
