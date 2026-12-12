"""Tune Connect relay: devices see each other, commands reach the right device, users stay apart."""
import pytest
from fastapi import FastAPI
from fastapi.testclient import TestClient
from starlette.websockets import WebSocketDisconnect

from app import auth, connect

TOKENS = {"tok-ann": ("ann", "s1"), "tok-ann2": ("ann", "s2"), "tok-bob": ("bob", "s3")}


@pytest.fixture
def client(monkeypatch):
    def fake_auth(token):
        if token not in TOKENS:
            raise auth.AuthError("bad")
        return TOKENS[token]
    monkeypatch.setattr(connect, "_authenticate", fake_auth)
    monkeypatch.setattr(connect, "hub", connect.Hub())
    app = FastAPI()
    app.include_router(connect.router)
    return TestClient(app)


def url(token, dev, name="Dev", kind="phone"):
    return f"/connect/ws?token={token}&id={dev}&name={name}&kind={kind}"


def next_of(ws, t):
    while True:
        m = ws.receive_json()
        if m["t"] == t:
            return m


def test_rejects_bad_token_and_bad_id(client):
    with pytest.raises(WebSocketDisconnect) as e:
        with client.websocket_connect(url("nope", "phone-1")) as ws:
            ws.receive_json()
    assert e.value.code == 4401
    with pytest.raises(WebSocketDisconnect) as e:
        with client.websocket_connect(url("tok-ann", "x")) as ws:
            ws.receive_json()
    assert e.value.code == 4400


def test_devices_see_each_other_and_states(client):
    with client.websocket_connect(url("tok-ann", "phone-1", "Pixel", "phone")) as phone:
        first = next_of(phone, "devices")
        assert first["you"] == "phone-1" and [d["name"] for d in first["devices"]] == ["Pixel"]
        with client.websocket_connect(url("tok-ann2", "desk-123", "My PC", "computer")) as pc:
            seen = next_of(phone, "devices")
            assert {d["id"] for d in seen["devices"]} == {"phone-1", "desk-123"}
            next_of(pc, "devices")
            pc.send_json({"t": "state", "state": {"isPlaying": True, "song": {"id": "s1", "title": "Song"}}})
            upd = next_of(phone, "devices")
            pc_state = next(d for d in upd["devices"] if d["id"] == "desk-123")["state"]
            assert pc_state["isPlaying"] is True and pc_state["song"]["id"] == "s1"
        gone = next_of(phone, "devices")
        assert [d["id"] for d in gone["devices"]] == ["phone-1"]


def test_commands_are_forwarded_to_the_target_only(client):
    with client.websocket_connect(url("tok-ann", "phone-1")) as phone, \
            client.websocket_connect(url("tok-ann2", "desk-123", kind="computer")) as pc:
        next_of(phone, "devices")
        phone.send_json({"t": "cmd", "to": "desk-123", "cmd": {"action": "pause"}})
        got = next_of(pc, "cmd")
        assert got == {"t": "cmd", "from": "phone-1", "cmd": {"action": "pause"}}
        phone.send_json({"t": "cmd", "to": "missing-1", "cmd": {"action": "pause"}})
        assert "isn't connected" in next_of(phone, "error")["message"]


def test_users_are_kept_apart(client):
    with client.websocket_connect(url("tok-ann", "phone-1")) as ann, \
            client.websocket_connect(url("tok-bob", "phone-2")) as bob:
        assert [d["id"] for d in next_of(bob, "devices")["devices"]] == ["phone-2"]
        bob.send_json({"t": "cmd", "to": "phone-1", "cmd": {"action": "pause"}})
        assert next_of(bob, "error")
        ann.send_json({"t": "ping"})
        assert next_of(ann, "pong") == {"t": "pong"}


def test_reconnect_with_same_id_replaces_the_old_socket(client):
    with client.websocket_connect(url("tok-ann", "phone-1")) as old:
        next_of(old, "devices")
        with client.websocket_connect(url("tok-ann", "phone-1")) as new:
            assert [d["id"] for d in next_of(new, "devices")["devices"]] == ["phone-1"]
            with pytest.raises(WebSocketDisconnect) as e:
                while True:
                    old.receive_json()
            assert e.value.code == 4009


def test_clean_name_and_state():
    assert connect.clean_name("  My\x00 PC  ", "computer") == "My PC"
    assert connect.clean_name("", "phone") == "Phone"
    assert connect.clean_name("x" * 100, "phone") == "x" * 60
    assert connect.clean_state(["a"]) == {}
    assert connect.clean_state({"a": 1}) == {"a": 1}
