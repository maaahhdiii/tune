import datetime as dt

import pytest
from fastapi import HTTPException

from app import stems


def test_clean_mix_clamps_and_keeps_only_known_stems():
    m = stems.clean_mix({"enabled": 0, "master": 9, "stems": {
        "vocals": {"on": False, "vol": 2.5, "eq": {"low": -40, "mid": "3", "high": float("nan")}},
        "bass": {"vol": -1, "solo": 1},
        "kazoo": {"vol": 1.2},
    }})
    assert m["enabled"] is False and m["master"] == stems.VOL_MAX
    assert m["stems"]["vocals"] == {"on": False, "vol": 1.5, "mute": False, "solo": False, "eq": {"low": -12.0, "mid": 3.0, "high": 0.0}}
    assert m["stems"]["bass"]["vol"] == 0.0 and m["stems"]["bass"]["solo"] is True
    assert "kazoo" not in m["stems"] and set(m["stems"]) == set(stems.STEMS)


def test_clean_mix_of_rubbish_is_the_default():
    assert stems.clean_mix(None) == stems.default_mix()
    assert stems.clean_mix({"stems": "x"}) == stems.default_mix()


def test_safe_file_refuses_anything_but_stem_files(tmp_path, monkeypatch):
    monkeypatch.setattr(stems, "STEMS_DIR", tmp_path)
    h = "a" * 64
    (tmp_path / h).mkdir()
    (tmp_path / h / "vocals_0.opus").write_bytes(b"x")
    (tmp_path / h / "manifest.json").write_text("{}")
    assert stems.safe_file(h, "vocals_0.opus").name == "vocals_0.opus"
    assert stems.safe_file(h, "manifest.json").name == "manifest.json"
    for hh, name in [(h, "../x"), (h, "kazoo_0.opus"), ("../" + h, "vocals_0.opus"), (h.upper(), "vocals_0.opus"), (h, "drums_0.opus")]:
        with pytest.raises(HTTPException):
            stems.safe_file(hh, name)


def test_availability_needs_switch_and_live_worker(monkeypatch):
    now = dt.datetime(2026, 12, 11, 12, 0, tzinfo=dt.timezone.utc)
    fresh = (now - dt.timedelta(seconds=20)).isoformat()
    stale = (now - dt.timedelta(seconds=300)).isoformat()
    monkeypatch.setattr(stems.appsettings, "state_get", lambda k, d=None: {"seenAt": fresh, "model": "htdemucs_6s"})
    w = stems.worker_state(now)
    assert w["online"] and stems.availability(True, w) == (True, None)
    assert stems.availability(False, w)[0] is False
    monkeypatch.setattr(stems.appsettings, "state_get", lambda k, d=None: {"seenAt": stale})
    assert stems.availability(True, stems.worker_state(now))[0] is False
    blocked = {"online": True, "blocked": "Not enough free memory"}
    assert stems.availability(True, blocked) == (False, "Not enough free memory")
