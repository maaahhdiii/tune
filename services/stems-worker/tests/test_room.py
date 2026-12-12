import importlib

import pytest

pytest.importorskip("resource")      # the worker runs on Linux only


def test_a_running_split_counts_its_own_memory(monkeypatch):
    main = importlib.import_module("worker.main")
    monkeypatch.setattr(main, "mem_limit_mb", lambda: 1280)
    monkeypatch.setattr(main, "pressure", lambda: 0.0)
    monkeypatch.setattr(main, "host_available_mb", lambda: 700)
    assert main.room() is not None                 # a new split waits for room
    assert main.room(held_mb=900) is None          # one already running keeps going with what it holds
    monkeypatch.setattr(main, "mem_limit_mb", lambda: 512)
    assert "cap" in main.room(held_mb=900)
