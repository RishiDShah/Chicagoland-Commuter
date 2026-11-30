# Runs the delay model training against the app's database (see deploy/compose.yaml, profile "predictor").
FROM python:3.13-slim
WORKDIR /predictor
COPY requirements.txt .
RUN pip install --no-cache-dir --index-url https://download.pytorch.org/whl/cpu torch \
    && pip install --no-cache-dir -r requirements.txt
COPY predictor predictor
ENTRYPOINT ["python", "-m", "predictor.train"]
