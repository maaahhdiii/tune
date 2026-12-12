import numpy as np
import pytest

from worker import separate

N = 4000          # a tiny "model window" for the test (the real one is 171990)


class _In:
    shape = [1, 2, N]


class FakeSession:
    """Stands in for the two-input ONNX export: stem k = (k + 1) × the input, all in the waveform output."""
    def get_inputs(self):
        return [_In(), _In()]

    def run(self, names, feeds):
        x = feeds["mix"][0]                                         # (2, N)
        t = np.stack([x * (k + 1) for k in range(6)])[None]        # (1, 6, 2, N)
        f = np.zeros((1, 6, 4, 2048, feeds["spec"].shape[3]), np.float32)
        return [f, t]


class FakeSingle:
    """Stands in for the one-input export (STFT inside the graph, output "stems")."""
    def get_inputs(self):
        return [_In()]

    def run(self, names, feeds):
        assert names == ["stems"] and set(feeds) == {"mix"}
        x = feeds["mix"][0]
        return [np.stack([x * (k + 1) for k in range(6)])[None]]


@pytest.mark.parametrize("fake", [FakeSession, FakeSingle])
@pytest.mark.parametrize("total", [N // 8, N, N + 1, 3 * N + 777, 10 * N])
def test_streaming_overlap_add_rebuilds_each_stem_exactly(tmp_path, monkeypatch, total, fake):
    monkeypatch.setattr(separate.demucs_np, "spec", lambda mix: np.zeros((1, 2, 2048, 4, 2), np.float32))
    monkeypatch.setattr(separate.demucs_np, "ispec", lambda f, n: np.zeros((6, 2, n), np.float32))
    rng = np.random.default_rng(total)
    mix = (rng.standard_normal((total, 2)) * 0.2 + 0.01).astype(np.float32)
    raw = tmp_path / "mix.f32"
    mix.tofile(raw)
    seen = []
    levels = separate.split(fake(), raw, tmp_path, total, seen.append)
    assert seen[-1] == 1.0
    for k, name in enumerate(separate.MODEL_ORDER):
        got = np.fromfile(tmp_path / f"{name}.f32", np.float32).reshape(-1, 2)
        assert got.shape == (total, 2)
        mean = mix.mean()                       # the DC offset goes back only into "other"
        want = (mix - mean) * (k + 1) + (mean if name == "other" else 0)
        np.testing.assert_allclose(got, want, atol=2e-5)
        assert levels[name] > -140


def test_windows_cover_the_song_with_quarter_overlap():
    for total in (1, N - 1, N, 2 * N, 7 * N + 3):
        w = separate.windows(total, N)
        assert w[0][0] == 0 and w[-1][1] == total
        for (a0, b0), (a1, _) in zip(w, w[1:]):
            assert a1 - a0 == N - N // 4 and b0 - a1 == N // 4
