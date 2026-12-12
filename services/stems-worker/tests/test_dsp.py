import numpy as np

from worker import dsp

SR = dsp.SR


def _write(tmp_path, x):
    raw = tmp_path / "mix.f32"
    np.ascontiguousarray(x, dtype=np.float32).tofile(raw)
    return raw


def _run(tmp_path, x):
    raw = _write(tmp_path, x)
    work = tmp_path / "work"
    work.mkdir()
    seen = []
    levels = dsp.split(raw, work, len(x), seen.append)
    out = {s: np.fromfile(work / f"{s}.f32", dtype=np.float32).reshape(-1, 2) for s in dsp.STEMS}
    assert seen[-1] == 1.0
    return out, levels


def _energy(y):
    return float((y.astype(np.float64) ** 2).sum())


def test_stems_add_back_up_to_the_song(tmp_path):
    rng = np.random.default_rng(1)
    x = (rng.standard_normal((SR * 3 + 777, 2)) * 0.1).astype(np.float32)
    out, levels = _run(tmp_path, x)
    total = sum(out.values())
    assert total.shape == x.shape
    assert np.max(np.abs(total - x)) < 1e-4
    assert set(levels) == set(dsp.STEMS)


def test_a_low_sustained_note_is_bass_and_clicks_are_drums(tmp_path):
    t = np.arange(SR * 20) / SR
    bass = 0.3 * np.sin(2 * np.pi * 55 * t)
    clicks = np.zeros_like(t)
    clicks[:: SR // 2] = 1.0                                     # a hit every half second
    clicks = np.convolve(clicks, np.exp(-np.arange(400) / 40), mode="same") * 0.5
    x = np.stack([bass + clicks, bass + clicks], axis=1).astype(np.float32)
    out, _ = _run(tmp_path, x)
    low = np.stack([bass, bass], axis=1)
    # the bass stem holds most of the sine's energy, and the drum stem most of the clicks'
    assert _energy(out["bass"]) > 0.6 * _energy(low)
    assert _energy(out["drums"]) > 0.4 * _energy(np.stack([clicks, clicks], axis=1))
    assert _energy(out["vocals"]) < 0.05 * _energy(x)


def test_a_melody_over_a_repeating_loop_goes_to_vocals(tmp_path):
    rng = np.random.default_rng(2)
    t = np.arange(SR * 24) / SR
    # a 2 s chord loop panned wide (repeats, not centred) ...
    loopL = sum(np.sin(2 * np.pi * f * t[: SR * 2]) for f in (220, 277, 330)) * 0.1
    loopR = sum(np.sin(2 * np.pi * f * t[: SR * 2] + 1) for f in (220, 277, 330)) * 0.03
    bg = np.stack([np.tile(loopL, 12), np.tile(loopR, 12)], axis=1)
    # ... and a centred, never-repeating "voice": a gliding tone with harmonics
    notes = rng.uniform(250, 500, size=48)                       # a new note every half second, never repeated
    f0 = np.repeat(notes, SR // 2)[: len(t)]
    ph = 2 * np.pi * np.cumsum(f0) / SR
    voice = sum(np.sin(k * ph) / k for k in (1, 2, 3)) * 0.15
    x = (bg + voice[:, None]).astype(np.float32)
    out, _ = _run(tmp_path, x)
    v = np.stack([voice, voice], axis=1)
    got = out["vocals"]
    # more of the voice than of the loop ends up in the vocal stem
    corr_v = float((got * v).sum()) / _energy(v)
    corr_bg = float((got * bg).sum()) / _energy(bg)
    assert corr_v > 0.4 and corr_v > 3 * corr_bg


def test_mono_songs_still_find_the_voice(tmp_path):
    rng = np.random.default_rng(3)
    t = np.arange(SR * 24) / SR
    loop = np.tile(sum(np.sin(2 * np.pi * f * t[: SR * 2]) for f in (220, 277, 330)) * 0.1, 12)
    f0 = np.repeat(rng.uniform(250, 500, size=48), SR // 2)[: len(t)]
    voice = sum(np.sin(k * 2 * np.pi * np.cumsum(f0) / SR) / k for k in (1, 2, 3)) * 0.15
    x = np.stack([loop + voice, loop + voice], axis=1).astype(np.float32)
    out, _ = _run(tmp_path, x)
    got = out["vocals"][:, 0]
    corr_v = float((got * voice).sum()) / float((voice ** 2).sum())
    corr_bg = float((got * loop).sum()) / float((loop ** 2).sum())
    # mono recordings give the method less to go on: about a fifth of the voice, still far more than the loop
    assert corr_v > 0.18 and corr_v > 3 * corr_bg
