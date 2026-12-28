FROM python:3.12-slim@sha256:df5f432ededef71dda688441d1e57f631b2427541ac6cce5cf65da41745d3f76
ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1 MONEY_DIR=/data
WORKDIR /app
COPY requirements.txt ./
RUN pip install --no-cache-dir --disable-pip-version-check --require-hashes --only-binary=:all: -r requirements.txt \
    && install -d -m 0700 -o 10001 -g 10001 /data
COPY *.py ./
COPY web/ web/
USER 10001:10001
EXPOSE 4296
HEALTHCHECK --interval=30s --start-period=5s --timeout=5s --retries=3 \
  CMD ["python", "-c", "from urllib.request import urlopen; urlopen('http://127.0.0.1:4296/api/auth/mode',timeout=3).close()"]
CMD ["python","-m","uvicorn","server:create_app","--factory","--host","0.0.0.0","--port","4296","--no-proxy-headers","--no-access-log","--limit-concurrency","12"]
