# Instrument separation worker (see worker/main.py). CPU only: ONNX Runtime, NumPy and FFmpeg.
FROM mwader/static-ffmpeg:7.1 AS ffmpeg

FROM python:3.12-slim AS model
# htdemucs_6s (Meta's Demucs, MIT) exported to ONNX with its STFT inside the graph, 7.8 s window, weights
# stored as fp16 (huggingface.co/StemSplitio/htdemucs-6s-onnx, MIT). Pinned by its SHA-256.
# Measured with the settings in separate.session(): ~0.9 GB peak per window.
ADD https://huggingface.co/StemSplitio/htdemucs-6s-onnx/resolve/main/htdemucs_6s_fp16weights.onnx /models/htdemucs_6s.onnx
RUN echo "7ce55792e2231c93fbf92de95f5fd5b3a5e6c89f7db690dfd693e8f1dce56869  /models/htdemucs_6s.onnx" | sha256sum -c - \
 && chmod 644 /models/htdemucs_6s.onnx      # ADD from a URL leaves it readable by root only

FROM python:3.12-slim
ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1 PIP_NO_CACHE_DIR=1 PIP_DISABLE_PIP_VERSION_CHECK=1 \
    OMP_NUM_THREADS=2 MALLOC_ARENA_MAX=2
COPY --from=ffmpeg /ffmpeg /usr/local/bin/ffmpeg
COPY --from=model /models /models
WORKDIR /srv
COPY requirements.txt .
RUN pip install -r requirements.txt
COPY worker ./worker
RUN useradd -u 1000 -M -s /usr/sbin/nologin app
USER app
CMD ["python", "-m", "worker.main"]
