"""NumPy STFT/iSTFT matching demucs HTDemucs._spec/_ispec (torch.stft normalized, centered, reflect).

Two exports of htdemucs_6s work: StemSplit's (7.8 s window, STFT inside the graph: the default, it is
the window the model was trained on) and AudioWeb's (3.9 s or 7.8 s, chunked attention), which takes the
mix and its spectrogram and gives back a spectral and a waveform part per stem; the result is then
iSTFT(spectral) + waveform, as in demucs. The two agree to ~1e-6 at 7.8 s.
"""
import math
import numpy as np

NFFT, HOP = 4096, 1024
WIN = (0.5 - 0.5 * np.cos(2 * np.pi * np.arange(NFFT) / NFFT)).astype(np.float32)  # periodic hann

def _stft(x):  # x (C, L) -> (C, 2049, frames) complex64
    x = np.pad(x, ((0, 0), (NFFT // 2, NFFT // 2)), mode="reflect")
    n = 1 + (x.shape[-1] - NFFT) // HOP
    idx = np.arange(NFFT)[None, :] + HOP * np.arange(n)[:, None]
    fr = x[:, idx] * WIN  # (C, n, NFFT)
    return (np.fft.rfft(fr, axis=-1) / math.sqrt(NFFT)).astype(np.complex64).transpose(0, 2, 1)

def _istft(z, length):  # z (..., 2049, n) -> (..., length)
    n = z.shape[-1]
    fr = np.fft.irfft(np.swapaxes(z, -1, -2) * math.sqrt(NFFT), n=NFFT, axis=-1).astype(np.float32) * WIN
    total = NFFT + HOP * (n - 1)
    out = np.zeros(z.shape[:-2] + (total,), np.float32)
    env = np.zeros(total, np.float32)
    for i in range(n):
        out[..., i * HOP:i * HOP + NFFT] += fr[..., i, :]
        env[i * HOP:i * HOP + NFFT] += WIN * WIN
    out /= np.where(env > 1e-11, env, 1.0)
    return out[..., NFFT // 2:NFFT // 2 + length]

def spec(mix):  # mix (2, N) -> model input (1, 2, 2048, le, 2)
    le = int(math.ceil(mix.shape[-1] / HOP))
    pad = HOP // 2 * 3
    x = np.pad(mix, ((0, 0), (pad, pad + le * HOP - mix.shape[-1])), mode="reflect")
    z = _stft(x)[:, :-1, 2:2 + le]
    return np.stack([z.real, z.imag], -1)[None].astype(np.float32)

def ispec(freq, length):  # freq (S, 4, 2048, le) -> (S, 2, length)
    S, _, F, T = freq.shape
    z = freq.reshape(S, 2, 2, F, T)
    z = z[:, :, 0] + 1j * z[:, :, 1]
    z = np.pad(z, ((0, 0), (0, 0), (0, 1), (2, 2)))
    pad = HOP // 2 * 3
    le = HOP * int(math.ceil(length / HOP)) + 2 * pad
    return _istft(z, le)[..., pad:pad + length]

def run(sess, mix):  # mix (2, N) exactly the model length -> (6, 2, N)
    """Either export: one input (STFT inside the graph, output "stems") or two (mix + spec, outputs
    "freq" and "time", the STFT done here)."""
    x = mix[None].astype(np.float32)
    if len(sess.get_inputs()) == 1:
        return sess.run(["stems"], {"mix": x})[0][0]
    f, t = sess.run(["freq", "time"], {"mix": x, "spec": spec(mix)})
    return ispec(f[0], mix.shape[-1]) + t[0]
