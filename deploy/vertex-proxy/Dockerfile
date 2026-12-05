FROM python:3.13-slim
WORKDIR /app
COPY --chown=10001:10001 gateway.py .
USER 10001:10001
CMD ["python", "-u", "gateway.py"]
