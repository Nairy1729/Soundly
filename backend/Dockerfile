FROM python:3.12-slim
RUN apt-get update && apt-get install -y --no-install-recommends ffmpeg && rm -rf /var/lib/apt/lists/*
WORKDIR /app
COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt && useradd --system soundly && install -d -o soundly /spool
COPY soundly_backend.py .
COPY fixtures fixtures
ENV SOUNDLY_SPOOL=/spool
USER soundly
EXPOSE 8787
CMD ["uvicorn", "soundly_backend:app", "--host", "0.0.0.0", "--port", "8787", "--no-access-log"]
