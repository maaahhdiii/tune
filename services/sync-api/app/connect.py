"""Tune Connect: your Tune apps (phone, PC) see each other and control each other, like Spotify Connect.

Each app keeps one WebSocket open to /connect/ws. The server only relays: it keeps, per user, the list of
connected devices with the playback state each last reported, sends that list to all of them whenever it
changes, and forwards commands ("pause", "next", "load this queue"...) from one device to another. Playback
itself always happens on a device, streaming from Navidrome as usual.

Messages are JSON objects with a "t" field:
  device -> server   {"t": "state", "state": {...}}               what this device is playing (or {} for nothing)
                     {"t": "cmd", "to": "<device id>", "cmd": {...}} control another device
                     {"t": "ping"}
  server -> device   {"t": "devices", "you": "<id>", "devices": [{"id", "name", "kind", "state"}, ...]}
                     {"t": "cmd", "from": "<device id>", "cmd": {...}}
                     {"t": "error", "message": "..."}
                     {"t": "pong"}

The sign-in is the app's bearer access token, in the Authorization header or (browsers can't set headers on
WebSockets) the "token" query parameter, which Caddy's access log redacts. A device only ever sees devices of
the same user. An open socket re-checks its session every few minutes, so signing out elsewhere ends it.
"""
from __future__ import annotations

import asyncio
import json
import logging
import re
import time
from dataclasses import dataclass, field

from fastapi import APIRouter, WebSocket, WebSocketDisconnect
from starlette.concurrency import run_in_threadpool

from . import auth

log = logging.getLogger("sync-api.connect")
router = APIRouter(prefix="/connect", tags=["connect"])

MAX_DEVICES = 10              # per user
MAX_MESSAGE = 256 * 1024      # a state with a long queue fits easily
MAX_RATE = 30                 # messages per second before a device is cut off
RECHECK_SECONDS = 300         # how often an open socket re-checks its session
KINDS = {"phone", "computer", "tablet", "web"}
_ID = re.compile(r"^[A-Za-z0-9_-]{6,64}$")


@dataclass
class Device:
    id: str
    name: str
    kind: str
    ws: WebSocket
    state: dict = field(default_factory=dict)
    connected_at: float = field(default_factory=time.time)

    def public(self) -> dict:
        return {"id": self.id, "name": self.name, "kind": self.kind, "state": self.state}


class Hub:
    """The connected devices of every user. One process (uvicorn runs a single worker), so memory is enough."""

    def __init__(self):
        self.users: dict[str, dict[str, Device]] = {}
        self.lock = asyncio.Lock()

    def devices(self, user: str) -> list[Device]:
        return list(self.users.get(user, {}).values())

    async def join(self, user: str, dev: Device) -> Device | None:
        """Adds [dev]; returns the device it replaces (same id: the app reconnected), which should be closed."""
        async with self.lock:
            devs = self.users.setdefault(user, {})
            old = devs.pop(dev.id, None)
            if len(devs) >= MAX_DEVICES:
                # drop the oldest connection rather than refusing the newest
                oldest = min(devs.values(), key=lambda d: d.connected_at)
                devs.pop(oldest.id)
                asyncio.create_task(_close(oldest.ws, 4008, "Too many devices"))
            devs[dev.id] = dev
        return old

    async def leave(self, user: str, dev: Device) -> bool:
        """Removes [dev] if it's still the registered connection for its id."""
        async with self.lock:
            devs = self.users.get(user, {})
            if devs.get(dev.id) is not dev:
                return False
            devs.pop(dev.id)
            if not devs:
                self.users.pop(user, None)
        return True

    async def broadcast(self, user: str) -> None:
        devs = self.devices(user)
        listing = [d.public() for d in devs]
        await asyncio.gather(*(_send(d.ws, {"t": "devices", "you": d.id, "devices": listing}) for d in devs))

    def find(self, user: str, device_id: str) -> Device | None:
        return self.users.get(user, {}).get(device_id)


hub = Hub()


async def _send(ws: WebSocket, msg: dict) -> None:
    try:
        await ws.send_text(json.dumps(msg, separators=(",", ":")))
    except Exception:          # the socket is closing; its own loop cleans up
        pass


async def _close(ws: WebSocket, code: int, reason: str) -> None:
    try:
        await ws.close(code, reason)
    except Exception:
        pass


def clean_name(name: str | None, kind: str) -> str:
    name = re.sub(r"[\x00-\x1f\x7f]", "", (name or "").strip())[:60]
    return name or ("Phone" if kind == "phone" else "Computer")


def clean_state(state) -> dict:
    """What a device reported it plays. Kept as sent (other Tune apps read it), but must be an object."""
    return state if isinstance(state, dict) else {}


def _authenticate(token: str) -> tuple[str, str]:
    """(username, session id) for a valid access token; raises auth.AuthError otherwise."""
    data = auth.verify_access(token)
    row = auth._load_session(data["sid"], "api")
    return row["username"], str(row["id"])


def _still_valid(session_id: str) -> bool:
    try:
        auth._load_session(session_id, "api")
        return True
    except Exception:
        return False


@router.websocket("/ws")
async def connect_ws(ws: WebSocket):
    q = ws.query_params
    header = ws.headers.get("authorization", "")
    token = header[7:].strip() if header.lower().startswith("bearer ") else (q.get("token") or "")
    device_id = q.get("id") or ""
    kind = q.get("kind") if q.get("kind") in KINDS else "computer"
    if not token or not _ID.match(device_id):
        await ws.close(4400, "Send token and a device id")
        return
    try:
        user, session_id = await run_in_threadpool(_authenticate, token)
    except Exception:
        await ws.close(4401, "Sign in again")
        return

    await ws.accept()
    dev = Device(device_id, clean_name(q.get("name"), kind), kind, ws)
    old = await hub.join(user, dev)
    if old is not None:
        await _close(old.ws, 4009, "Connected again")
    log.info("connect: device joined", extra={"user": user, "device": dev.name, "kind": kind})
    await hub.broadcast(user)

    window_start, count = time.monotonic(), 0
    checked = time.monotonic()
    try:
        while True:
            try:
                raw = await asyncio.wait_for(ws.receive_text(), timeout=60)
            except asyncio.TimeoutError:
                raw = None
            now = time.monotonic()
            if now - checked > RECHECK_SECONDS:
                checked = now
                if not await run_in_threadpool(_still_valid, session_id):
                    await _close(ws, 4401, "Signed out")
                    break
            if raw is None:
                continue
            if now - window_start >= 1:
                window_start, count = now, 0
            count += 1
            if count > MAX_RATE:
                await _close(ws, 4029, "Too many messages")
                break
            if len(raw) > MAX_MESSAGE:
                await _send(ws, {"t": "error", "message": "Message too large"})
                continue
            try:
                msg = json.loads(raw)
            except json.JSONDecodeError:
                continue
            if not isinstance(msg, dict):
                continue
            t = msg.get("t")
            if t == "ping":
                await _send(ws, {"t": "pong"})
            elif t == "state":
                dev.state = clean_state(msg.get("state"))
                await hub.broadcast(user)
            elif t == "cmd":
                target = hub.find(user, str(msg.get("to") or ""))
                cmd = msg.get("cmd")
                if target is None:
                    await _send(ws, {"t": "error", "message": "That device isn't connected anymore"})
                elif isinstance(cmd, dict):
                    await _send(target.ws, {"t": "cmd", "from": dev.id, "cmd": cmd})
    except WebSocketDisconnect:
        pass
    finally:
        if await hub.leave(user, dev):
            log.info("connect: device left", extra={"user": user, "device": dev.name})
            await hub.broadcast(user)
