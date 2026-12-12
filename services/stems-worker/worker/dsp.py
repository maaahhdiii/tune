"""Splitting a song with signal processing alone: no AI model, no training data, little memory.

Published, training-free methods, all on the song's spectrogram (4096-point STFT, 1024 hop):

- Drums: harmonic/percussive separation by median filtering (D. FitzGerald, "Harmonic/percussive
  separation using median filtering", DAFx 2010). Sustained notes are horizontal lines in a spectrogram
  and drum hits vertical ones; a median along time keeps the first, a median along frequency the second.
- Vocals: REPET-SIM (Z. Rafii and B. Pardo, "Music/voice separation using the similarity matrix",
  ISMIR 2012; FitzGerald, "Vocal separation using nearest neighbours and median filtering", ISSC 2012).
  The accompaniment repeats through a song and the voice doesn't: for every moment, the median of the
  most similar moments elsewhere in the song is the accompaniment, the rest is the voice. "Similar" is
  measured on the side channel (left minus right) when the song is stereo: a centred voice isn't in it,
  so a loud voice can't make the moments where it sings the same note look alike (measured on a test
  mix: 92 % of the voice kept instead of 16 %). Mono songs use the log-compressed spectrum. Narrowed to
  sound in the centre of the stereo image (C. Avendano and J.-M. Jot, "A frequency-domain approach to
  multichannel upmix", JAES 2004) and to the voice's frequency range.
- Bass: the sustained, non-vocal part below about 250 Hz.
- Other: everything else.

Soft (Wiener-style) masks that add up to one at every point, so the four stems always add back up to the
song exactly. Guitar and piano can't be told apart this way, so this splits into four stems, not six.

Memory: two passes over the song in 12 s blocks. Kept for the whole song: its mono magnitude spectrogram
(float16) and a small feature per frame for the similarity search: about 45 MB for 4 minutes.
"""
from __future__ import annotations

import math
from pathlib import Path
from typing import Callable

import numpy as np
from scipy.ndimage import median_filter

from .separate import SR, _drop_cache, _read

STEMS = ("vocals", "drums", "bass", "other")
N_FFT, HOP = 4096, 1024
BINS = N_FFT // 2 + 1
SEG = 512                      # frames per block (about 12 s)
CTX = 16                       # extra frames each side for the median filters
KERNEL = 17                    # median filter length, frames and bins (FitzGerald)
NEIGHBOURS = 60                # similar frames used for the accompaniment (REPET-SIM)
MIN_GAP_S = 1.0                # ... at least this far from the frame itself
FEAT_HZ = 5000                 # similarity is measured on 0..5 kHz
SIDE_MIN = 0.05                # side/mid energy above which a song counts as stereo
EPS = 1e-10

_WIN = (0.5 - 0.5 * np.cos(2 * np.pi * np.arange(N_FFT) / N_FFT)).astype(np.float32)    # periodic Hann
_FREQ = np.arange(BINS) * SR / N_FFT


def _ramp(f: np.ndarray, a: float, b: float) -> np.ndarray:
    """0 below a, 1 above b, smooth between (raised cosine)."""
    x = np.clip((f - a) / (b - a), 0, 1)
    return (0.5 - 0.5 * np.cos(np.pi * x)).astype(np.float32)


VOICE_BAND = (_ramp(_FREQ, 90, 180) * (1 - 0.7 * _ramp(_FREQ, 9000, 16000)))[:, None]
BASS_BAND = (1 - _ramp(_FREQ, 150, 300))[:, None]


def frame_count(total: int) -> int:
    return total // HOP + 1


def stft(raw: Path, total: int, t0: int, t1: int) -> np.ndarray:
    """Frames [t0, t1) of the stereo song, centred on t*HOP: complex64 (2, BINS, t1 - t0)."""
    a, b = t0 * HOP - N_FFT // 2, (t1 - 1) * HOP + N_FFT // 2
    x = np.zeros((b - a, 2), np.float32)
    ra, rb = max(0, a), min(total, b)
    if rb > ra:
        x[ra - a: rb - a] = _read(raw, ra, rb)
    fr = np.lib.stride_tricks.sliding_window_view(x, N_FFT, axis=0)[::HOP]      # (T, 2, N_FFT)
    return np.fft.rfft(fr * _WIN, axis=-1).astype(np.complex64).transpose(1, 2, 0)


def wiener(a: np.ndarray, b: np.ndarray) -> np.ndarray:
    """a's share where a and b compete: a² / (a² + b²)."""
    a2, b2 = a * a, b * b
    return a2 / (a2 + b2 + EPS)


def masks(X: np.ndarray, M: np.ndarray, ctx: tuple[int, int], B: np.ndarray) -> dict[str, np.ndarray]:
    """The four stems' masks for one block. X: stereo STFT (2, F, T); M: mono magnitude with ctx frames of
    context on each side; B: the repeating accompaniment's magnitude (F, T)."""
    lo, hi = ctx
    H = median_filter(M, size=(1, KERNEL), mode="reflect")[:, lo: M.shape[1] - hi]
    P = median_filter(M, size=(KERNEL, 1), mode="reflect")[:, lo: M.shape[1] - hi]
    Ms = M[:, lo: M.shape[1] - hi]
    perc = wiener(P, H)                                          # drum hits
    fg = np.maximum(Ms - np.minimum(B, Ms), 0)
    voice = wiener(fg, np.minimum(B, Ms))                        # what doesn't repeat
    aL, aR = np.abs(X[0]), np.abs(X[1])
    centre = (2 * aL * aR / (aL * aL + aR * aR + EPS)) ** 2      # 1 in the middle of the stereo image
    v = voice * centre * VOICE_BAND * (1 - perc)
    v = median_filter(v, size=(3, 3), mode="nearest")            # fewer isolated specks ("musical noise")
    d = (1 - v) * perc
    b = (1 - v) * (1 - perc) * BASS_BAND
    o = np.clip(1 - v - d - b, 0, 1)
    return {"vocals": v, "drums": d, "bass": b, "other": o}


def _unit(f: np.ndarray) -> np.ndarray:
    return f / (np.linalg.norm(f, axis=1, keepdims=True) + EPS)


def _features(m: np.ndarray, top: int) -> np.ndarray:
    """(T, top) unit vectors of the compressed spectrum, for cosine similarity between frames."""
    return _unit(np.sqrt(m[:top]).T.astype(np.float32))


def _log_features(m: np.ndarray, top: int) -> np.ndarray:
    return _unit((np.log1p(100 * m[:top]) ** 2).T.astype(np.float32))


def similarity_features(side: np.ndarray, mono: np.ndarray, stereo: bool) -> np.ndarray:
    """What frames are compared on: the side channel for stereo songs, else the (log) mono spectrum.
    Mixing any mono into a stereo song's features lets the voice back in (test mix: 93 % -> 30 %)."""
    return side if stereo else mono


def accompaniment(Mg: np.ndarray, F: np.ndarray, t0: int, t1: int) -> np.ndarray:
    """REPET-SIM: for each frame in [t0, t1), the median magnitude of its most similar frames elsewhere."""
    T = F.shape[0]
    gap = int(MIN_GAP_S * SR / HOP)
    out = np.empty((Mg.shape[0], t1 - t0), np.float32)
    k = min(NEIGHBOURS, max(1, T - 2 * gap - 1))
    for a in range(t0, t1, 64):
        b = min(t1, a + 64)
        s = F[a:b] @ F.T                                         # (n, T)
        rows = np.arange(a, b)[:, None]
        s[np.abs(np.arange(T)[None, :] - rows) < gap] = -np.inf
        s[s <= 0] = -np.inf
        idx = np.argpartition(-s, k - 1, axis=1)[:, :k] if k < T else np.argsort(-s, axis=1)[:, :k]
        bad = ~np.isfinite(np.take_along_axis(s, idx, axis=1))
        idx = np.where(bad, rows, idx)                           # no similar frame: itself (no voice there)
        out[:, a - t0: b - t0] = np.median(Mg[:, idx].astype(np.float32), axis=2)
    return out


def split(raw: Path, work: Path, total: int, progress: Callable[[float], None],
          check: Callable[[], None] = lambda: None) -> dict:
    """Writes work/<stem>.f32 (raw stereo float32) for the four stems; returns their levels (dBFS RMS)."""
    T = frame_count(total)
    top = int(FEAT_HZ * N_FFT / SR) + 1
    blocks = [(t, min(T, t + SEG)) for t in range(0, T, SEG)]
    steps = 2 * len(blocks)
    # pass 1: the whole song's mono magnitude, and the similarity features
    Mg = np.empty((BINS, T), np.float16)
    Fs = np.empty((T, top), np.float32)
    Fm = np.empty((T, top), np.float32)
    e_side = e_mid = 0.0
    for i, (t0, t1) in enumerate(blocks):
        check()
        X = stft(raw, total, t0, t1)
        m = np.abs(X).mean(axis=0)
        side = np.abs(X[0] - X[1])
        e_side += float((side.astype(np.float64) ** 2).sum())
        e_mid += float((np.abs(X[0] + X[1]).astype(np.float64) ** 2).sum())
        Mg[:, t0:t1] = m
        Fs[t0:t1] = _features(side, top)
        Fm[t0:t1] = _log_features(m, top)
        progress((i + 1) / steps)
    F = similarity_features(Fs, Fm, e_side > SIDE_MIN * e_mid)
    del Fs, Fm
    # pass 2: masks per block, inverse STFT, streaming overlap-add to the stem files
    files = {s: open(work / f"{s}.f32", "wb") for s in STEMS}
    sq = dict.fromkeys(STEMS, 0.0)
    written = 0
    pend = np.zeros((len(STEMS), 0, 2), np.float32)
    pw = np.zeros(0, np.float32)
    try:
        for i, (t0, t1) in enumerate(blocks):
            check()
            X = stft(raw, total, t0, t1)
            c0, c1 = max(0, t0 - CTX), min(T, t1 + CTX)
            M = Mg[:, c0:c1].astype(np.float32)
            W = masks(X, M, (t0 - c0, c1 - t1), accompaniment(Mg, F, t0, t1))
            n = t1 - t0
            start = t0 * HOP - N_FFT // 2
            seg = np.zeros((len(STEMS), (n - 1) * HOP + N_FFT, 2), np.float32)
            wsum = np.zeros((n - 1) * HOP + N_FFT, np.float32)
            for j, s in enumerate(STEMS):
                y = np.fft.irfft(X * W[s][None], n=N_FFT, axis=1).astype(np.float32)   # (2, N_FFT, n)
                y *= _WIN[None, :, None]
                for t in range(n):
                    seg[j, t * HOP: t * HOP + N_FFT] += y[:, :, t].T
            for t in range(n):
                wsum[t * HOP: t * HOP + N_FFT] += _WIN * _WIN
            k = pend.shape[1]
            seg[:, :k] += pend
            wsum[:k] += pw
            cut = (t1 * HOP - N_FFT // 2) - start if t1 < T else seg.shape[1]   # final: no later frame reaches it
            done = seg[:, :cut] / np.maximum(wsum[:cut], 1e-3)[None, :, None]
            # the song's samples start at 0: drop what lies before it and after its end
            a = max(0, -start)
            b = min(cut, total - start)
            for j, s in enumerate(STEMS):
                d = np.ascontiguousarray(done[j, a:b])
                sq[s] += float((d.astype(np.float64) ** 2).sum())
                files[s].write(d.tobytes())
                if i % 8 == 7:
                    _drop_cache(files[s])
            written += max(0, b - a)
            pend, pw = seg[:, cut:].copy(), wsum[cut:].copy()
            progress((len(blocks) + i + 1) / steps)
    finally:
        for f in files.values():
            _drop_cache(f)
            f.close()
    if written != total:
        raise RuntimeError(f"internal error: wrote {written} samples of {total}")
    levels = {}
    for s in STEMS:
        rms = math.sqrt(sq[s] / (total * 2))
        levels[s] = round(20 * math.log10(rms), 1) if rms > 1e-7 else -140.0
    return levels
