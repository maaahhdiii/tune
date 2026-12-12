"""Splitting one song into stems, with memory kept flat whatever the song's length.

decode(): FFmpeg turns the file into raw 44.1 kHz stereo float32 on disk.
split():  the model runs on 7.8 s windows (25 % overlap, linear cross-fades, like demucs' apply_model);
          finished samples stream straight to one raw file per stem (only the overlap waiting for the
          next window stays in memory), so RAM holds the model and one window: about 1 GB peak,
          measured, for any song length.
encode(): each stem is cut into 20 s chunks (plus 1 s on each side, so the player can join them without
          a seam) and encoded to Ogg Opus.

Only ONNX Runtime on the CPU: no GPU, no network, no cloud.
"""
from __future__ import annotations

import json
import math
import os
import subprocess
import time
from pathlib import Path
from typing import Callable

import numpy as np

from . import demucs_np

SR = 44100
MODEL_ORDER = ("drums", "bass", "other", "vocals", "guitar", "piano")     # the model's output order
STEMS = ("vocals", "drums", "bass", "guitar", "piano", "other")          # the apps' order
CHUNK_S, PAD_S = 20, 1
OPUS_KBPS = 96
FFMPEG = os.environ.get("FFMPEG", "ffmpeg")


class Cancelled(Exception):
    pass


def session(model_path: str, threads: int):
    """An ONNX Runtime session set up for the least memory: no graph rewrites (constant folding in this
    model multiplies its peak by four), no memory arena (it keeps the peak allocated for good)."""
    import onnxruntime as ort
    o = ort.SessionOptions()
    o.intra_op_num_threads = threads
    o.inter_op_num_threads = 1
    o.execution_mode = ort.ExecutionMode.ORT_SEQUENTIAL
    o.enable_cpu_mem_arena = False
    o.enable_mem_pattern = False
    o.graph_optimization_level = ort.GraphOptimizationLevel.ORT_DISABLE_ALL
    o.add_session_config_entry("session.disable_prepacking", "1")
    return ort.InferenceSession(model_path, o, providers=["CPUExecutionProvider"])


def decode(src: str, raw: Path, max_seconds: float) -> int:
    """FFmpeg → raw f32le stereo 44.1 kHz. Returns the number of samples."""
    cmd = [FFMPEG, "-nostdin", "-hide_banner", "-loglevel", "error", "-y", "-i", src, "-map", "0:a:0",
           "-t", str(max_seconds), "-ac", "2", "-ar", str(SR), "-f", "f32le", str(raw)]
    r = subprocess.run(_nice(cmd), capture_output=True, text=True, errors="replace", timeout=600)
    if r.returncode != 0:
        raise RuntimeError("Couldn't read the song: " + ((r.stderr.strip().splitlines() or ["ffmpeg failed"])[-1])[:160])
    n = raw.stat().st_size // 8
    if n < SR:
        raise RuntimeError("The song is too short to split")
    return n


def _nice(cmd: list[str]) -> list[str]:
    return ["nice", "-n", "19", *cmd] if os.name != "nt" else cmd


def windows(total: int, n: int) -> list[tuple[int, int]]:
    """Window starts/ends: 25 % overlap, the last one may be shorter (it is zero-padded for the model)."""
    stride = n - n // 4
    count = max(1, math.ceil(max(0, total - n // 4) / stride))
    return [(i * stride, min(i * stride + n, total)) for i in range(count)]


def fade_window(n: int) -> np.ndarray:
    overlap = n // 4
    w = np.ones(n, dtype=np.float32)
    fade = np.linspace(0, 1, overlap + 2, dtype=np.float32)[1:-1]      # never exactly 0 at the very ends
    w[:overlap] = fade
    w[-overlap:] = fade[::-1]
    return w


def _read(path: Path, a: int, b: int) -> np.ndarray:
    """Samples [a, b) of a raw stereo f32 file, read (not mapped: mapped pages would count as our memory)."""
    return np.fromfile(path, dtype=np.float32, count=(b - a) * 2, offset=a * 8).reshape(-1, 2)


def _drop_cache(f) -> None:
    """Writes the file out and lets the kernel forget its pages (they'd count against the container's cap)."""
    f.flush()
    if hasattr(os, "posix_fadvise"):
        os.fdatasync(f.fileno())
        os.posix_fadvise(f.fileno(), 0, 0, os.POSIX_FADV_DONTNEED)


def split(sess, raw: Path, work: Path, total: int, progress: Callable[[float], None],
          check: Callable[[], None] = lambda: None) -> dict:
    """Runs the model over the whole song and writes work/<stem>.f32 (raw stereo float32) for each stem.

    Streaming overlap-add: only the overlap still waiting for the next window is kept in memory; finished
    samples go straight to the stem files. Returns each stem's level (dBFS RMS)."""
    n = sess.get_inputs()[0].shape[-1]
    # demucs normalises the whole song by its mono mix before splitting, and undoes it after
    s1 = s2 = 0.0
    for a in range(0, total, SR * 30):
        m = _read(raw, a, min(total, a + SR * 30)).mean(axis=1, dtype=np.float64)
        s1 += m.sum(); s2 += (m * m).sum()
    mean = s1 / total
    std = math.sqrt(max(1e-12, s2 / total - mean * mean))
    win = fade_window(n)
    spans = windows(total, n)
    files = [open(work / f"{s}.f32", "wb") for s in MODEL_ORDER]
    sq = [0.0] * 6
    pend = np.zeros((6, 0, 2), np.float32)
    pw = np.zeros(0, np.float32)
    try:
        for i, (a, b) in enumerate(spans):
            check()
            L = b - a
            x = np.zeros((2, n), dtype=np.float32)
            x[:, :L] = ((_read(raw, a, b) - mean) / std).T
            y = demucs_np.run(sess, x)                                   # (6, 2, n)
            part = (y[:, :, :L] * win[:L]).transpose(0, 2, 1).copy()      # (6, L, 2)
            cw = win[:L].copy()
            k = pend.shape[1]
            part[:, :k] += pend
            cw[:k] += pw
            cut = spans[i + 1][0] - a if i + 1 < len(spans) else L       # all before the next window is final
            done = part[:, :cut] / cw[:cut, None] * std
            done[MODEL_ORDER.index("other")] += mean                    # the DC offset (~0) goes back once
            for j, f in enumerate(files):
                d = np.ascontiguousarray(done[j], dtype=np.float32)
                sq[j] += float((d.astype(np.float64) ** 2).sum())
                f.write(d.tobytes())
                if i % 8 == 7:
                    _drop_cache(f)
            pend, pw = part[:, cut:].copy(), cw[cut:].copy()
            progress((i + 1) / len(spans))
    finally:
        for f in files:
            _drop_cache(f)
            f.close()
    levels = {}
    for j, s in enumerate(MODEL_ORDER):
        rms = math.sqrt(sq[j] / (total * 2))
        levels[s] = round(20 * math.log10(rms), 1) if rms > 1e-7 else -140.0
    return levels


def encode(work: Path, total: int, dest: Path, progress: Callable[[float], None],
           check: Callable[[], None] = lambda: None, stems: tuple[str, ...] = STEMS) -> int:
    """Writes <stem>_<n>.opus: 20 s chunks with 1 s of overlap each side. Returns the number of chunks."""
    chunks = math.ceil(total / (CHUNK_S * SR))
    jobs = len(stems) * chunks
    done = 0
    for s in stems:
        for c in range(chunks):
            check()
            a = max(0, (c * CHUNK_S - PAD_S) * SR)
            b = min(total, ((c + 1) * CHUNK_S + PAD_S) * SR)
            _opus(_read(work / f"{s}.f32", a, b), dest / f"{s}_{c}.opus")
            done += 1
            progress(done / jobs)
    return chunks


def _opus(pcm: np.ndarray, path: Path) -> None:
    cmd = [FFMPEG, "-nostdin", "-hide_banner", "-loglevel", "error", "-y", "-f", "f32le", "-ar", str(SR), "-ac", "2",
           "-i", "-", "-c:a", "libopus", "-b:a", f"{OPUS_KBPS}k", "-vbr", "on", "-application", "audio", str(path)]
    r = subprocess.run(_nice(cmd), input=pcm.tobytes(), capture_output=True, timeout=300)
    if r.returncode != 0:
        raise RuntimeError("Couldn't encode a stem: " + r.stderr.decode(errors="replace").strip()[-160:])


def manifest(file_hash: str, model: str, total: int, chunks: int, levels: dict, seconds: float,
             stems: tuple[str, ...] = STEMS) -> dict:
    return {"version": 1, "hash": file_hash, "model": model, "sampleRate": SR, "duration": round(total / SR, 3),
            "chunkSeconds": CHUNK_S, "padSeconds": PAD_S, "chunks": chunks, "format": "opus",
            "stems": [{"name": s, "levelDb": levels[s]} for s in stems], "seconds": round(seconds, 1),
            "made": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime())}


def write_manifest(dest: Path, m: dict) -> None:
    (dest / "manifest.json").write_text(json.dumps(m), encoding="utf-8")
