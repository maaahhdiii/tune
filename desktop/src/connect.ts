// Tune Connect on this computer (protocol: services/sync-api/app/connect.py). Reports what plays here, runs
// commands from your phone, and lets this computer control the phone, like Spotify Connect.
import { withoutHidden } from "./hidden";
import { accessToken, connectUrl, getSession, type Song } from "./api";
import * as P from "./player";
import { Store } from "./store";

export interface DeviceState {
  song?: Song | null; isPlaying?: boolean; positionMs?: number; durationMs?: number; shuffle?: boolean;
  repeat?: P.Repeat; volume?: number | null; contextName?: string | null; contextId?: string | null; queue?: Song[];
}
export interface Device { id: string; name: string; kind: string; state: DeviceState }
export interface Command {
  action: string; positionMs?: number; volume?: number; on?: boolean; mode?: string; index?: number;
  songs?: Song[]; play?: boolean; shuffle?: boolean; contextName?: string; contextId?: string;
}

/** What the player bar shows: this computer, or the device it controls. */
export interface View {
  song?: Song; isPlaying: boolean; isBuffering: boolean; positionMs: number; durationMs: number;
  shuffle: boolean; smart?: boolean; repeat: P.Repeat; volume?: number; queue: Song[]; contextName?: string; contextId?: string;
  remote?: { id: string; name: string; kind: string };
}

const MAX_QUEUE = 99;
export const deviceId: string = localStorage.getItem("tune.deviceId") ?? (() => {
  const a = new Uint8Array(9); crypto.getRandomValues(a);
  const id = "desktop-" + Array.from(a, (b) => b.toString(16).padStart(2, "0")).join("");
  localStorage.setItem("tune.deviceId", id);
  return id;
})();
export const deviceName = new Store("This computer");

export const devices = new Store<Device[]>([]);      // the others
export const connected = new Store(false);
export const target = new Store<{ device: Device; receivedAt: number } | null>(null);
export const notices = new Store<string | null>(null);

let ws: WebSocket | null = null;
let stopped = true;
let backoff = 2000;
let playingBefore = new Set<string>();

// ---------------------------------------------------------------- what the UI shows

function localView(): View {
  const s = P.local.get();
  return {
    song: P.current(s), isPlaying: s.isPlaying, isBuffering: s.isBuffering, positionMs: s.positionMs, durationMs: s.durationMs,
    shuffle: s.shuffle, smart: s.smart, repeat: s.repeat, volume: s.volume, queue: P.upNext(s), contextName: s.contextName, contextId: s.contextId,
  };
}

export function remoteView(t: { device: Device; receivedAt: number }, now = Date.now()): View {
  const st = t.device.state || {};
  const song = st.song ?? undefined;
  const dur = st.durationMs || (song?.duration ?? 0) * 1000;
  let pos = (st.positionMs ?? 0) + (st.isPlaying ? now - t.receivedAt : 0);
  if (dur > 0) pos = Math.min(pos, dur);
  return {
    song, isPlaying: !!st.isPlaying, isBuffering: false, positionMs: pos, durationMs: dur, shuffle: !!st.shuffle,
    repeat: (st.repeat as P.Repeat) || "off", volume: st.volume ?? undefined, queue: st.queue ?? [],
    contextName: st.contextName ?? undefined, contextId: st.contextId ?? undefined,
    remote: { id: t.device.id, name: t.device.name, kind: t.device.kind },
  };
}

export const view = new Store<View>(localView());
const refreshView = () => { const t = target.get(); view.set(t ? remoteView(t) : localView()); };
P.local.subscribe(() => { if (!target.get()) refreshView(); });
target.subscribe(refreshView);
setInterval(() => { const t = target.get(); if (t?.device.state?.isPlaying) refreshView(); }, 500);

// ---------------------------------------------------------------- controls (here, or on the controlled device)

function send(msg: object): boolean {
  if (!ws || ws.readyState !== WebSocket.OPEN) return false;
  ws.send(JSON.stringify(msg));
  return true;
}
function sendCommand(to: string, cmd: Command) { return send({ t: "cmd", to, cmd }); }
function remote(cmd: Command): boolean {
  const t = target.get();
  return !!t && sendCommand(t.device.id, cmd);
}
/** Shows a change on the controlled device right away, before its next report. */
function optimistic(p: Partial<DeviceState>) {
  const t = target.get();
  if (t) target.set({ device: { ...t.device, state: { ...t.device.state, ...p } }, receivedAt: Date.now() });
}

export const controls = {
  play(all: Song[], at = 0, opts: { shuffle?: boolean; contextName?: string; contextId?: string } = {}) {
    if (!all.length) return;
    const { songs, index } = withoutHidden(all, opts.shuffle && at === 0 ? -1 : at);   // hidden songs are skipped
    if (remote({ action: "load", songs: songs.map(clean), index, play: true, shuffle: opts.shuffle ?? false,
      contextName: opts.contextName, contextId: opts.contextId })) return;
    P.play(songs, index, opts);
  },
  togglePlay() {
    const t = target.get();
    if (t) { optimistic({ isPlaying: !t.device.state.isPlaying, positionMs: remoteView(t).positionMs }); remote({ action: "toggle" }); }
    else P.togglePlay();
  },
  next() { if (!remote({ action: "next" })) P.next(); },
  previous() { if (!remote({ action: "previous" })) P.previous(); },
  seek(ms: number) { if (remote({ action: "seek", positionMs: Math.round(ms) })) optimistic({ positionMs: ms }); else P.seek(ms); },
  setVolume(v: number) { if (remote({ action: "volume", volume: v })) optimistic({ volume: v }); else P.setVolume(v); },
  /** Off → shuffle → Smart Shuffle → off here; on another device, shuffle on or off. */
  toggleShuffle() {
    const on = !view.get().shuffle;
    if (remote({ action: "shuffle", on })) optimistic({ shuffle: on }); else P.cycleShuffle();
  },
  cycleRepeat() {
    const r = view.get().repeat;
    const mode: P.Repeat = r === "off" ? "all" : r === "all" ? "one" : "off";
    if (remote({ action: "repeat", mode })) optimistic({ repeat: mode }); else P.setRepeat(mode);
  },
  skipTo(i: number) { if (!remote({ action: "skipTo", index: i })) P.skipTo(i); },
  remove(i: number) { if (!remote({ action: "remove", index: i })) P.removeAt(i); },
  clearQueue() { if (!remote({ action: "clearQueue" })) P.clearUpNext(); },
  playNext(songs: Song[]) { if (!remote({ action: "playNext", songs: songs.map(clean) })) P.playNext(songs); },
  addToQueue(songs: Song[]) { if (!remote({ action: "addToQueue", songs: songs.map(clean) })) P.addToQueue(songs); },
  /** Reorders up next. Only here: the phone's queue is reordered on the phone. */
  move(from: number, to: number) { if (target.get()) notices.set("Reorder the queue on the device that's playing"); else P.moveInQueue(from, to); },
};

/** The protocol's song: the server's fields only (a Spotify image URL means nothing to the phone). */
function clean(s: Song): Song {
  const { image: _image, suggested: _suggested, ...rest } = s;
  return rest;
}

// ---------------------------------------------------------------- commands from other devices

export function execute(cmd: Command) {
  switch (cmd.action) {
    case "play": P.resume(); break;
    case "pause": P.pause(); break;
    case "toggle": P.togglePlay(); break;
    case "next": P.next(); break;
    case "previous": P.previous(); break;
    case "seek": if (cmd.positionMs != null) P.seek(cmd.positionMs); break;
    case "volume": if (cmd.volume != null) P.setVolume(cmd.volume); break;
    case "shuffle": P.setShuffle(cmd.on ?? !P.local.get().shuffle); break;
    case "repeat": P.setRepeat((cmd.mode as P.Repeat) || "off"); break;
    case "skipTo": if (cmd.index != null) P.skipTo(cmd.index); break;
    case "remove": if (cmd.index != null) P.removeAt(cmd.index); break;
    case "clearQueue": P.clearUpNext(); break;
    case "playNext": if (cmd.songs?.length) P.playNext(cmd.songs); break;
    case "addToQueue": if (cmd.songs?.length) P.addToQueue(cmd.songs); break;
    case "load":
      if (cmd.songs?.length) {
        target.set(null);       // playback moved here: this computer's controls act here again
        P.play(cmd.songs, cmd.index ?? 0, { shuffle: cmd.shuffle ?? false, contextName: cmd.contextName, contextId: cmd.contextId,
          positionMs: cmd.positionMs ?? 0, autoplay: cmd.play ?? true });
      }
      break;
  }
}

// ---------------------------------------------------------------- reporting this computer

export function localDeviceState(): DeviceState {
  const s = P.local.get();
  const song = P.current(s);
  if (!song) return {};
  return {
    song: clean(song), isPlaying: s.isPlaying, positionMs: Math.round(s.positionMs), durationMs: Math.round(s.durationMs),
    shuffle: s.shuffle, repeat: s.repeat, volume: s.volume, contextName: s.contextName ?? null, contextId: s.contextId ?? null,
    queue: P.upNext(s).slice(0, MAX_QUEUE).map(clean),
  };
}
const report = () => send({ t: "state", state: localDeviceState() });
P.changes.subscribe(report);
setInterval(() => { if (P.local.get().isPlaying) report(); }, 15_000);

// ---------------------------------------------------------------- the link

function onDevices(all: Device[]) {
  const others = all.filter((d) => d.id !== deviceId);
  devices.set(others);
  const now = Date.now();
  const t = target.get();
  const playing = new Set(others.filter((d) => d.state?.isPlaying && d.state.song).map((d) => d.id));
  if (t) {
    const fresh = others.find((d) => d.id === t.device.id);
    target.set(fresh ? { device: fresh, receivedAt: now } : null);
  } else if (!P.local.get().isPlaying) {
    // like Spotify: when your phone starts playing, this computer shows it and controls it
    const started = others.find((d) => playing.has(d.id) && !playingBefore.has(d.id));
    if (started) target.set({ device: started, receivedAt: now });
  }
  playingBefore = playing;
}

async function open() {
  if (stopped || !getSession()) return;
  let url: string;
  try { url = await connectUrl(deviceId, deviceName.get()); }
  catch { schedule(); return; }
  const sock = new WebSocket(url);
  ws = sock;
  sock.onopen = () => { connected.set(true); backoff = 2000; report(); };
  sock.onmessage = (e) => {
    let m: any;
    try { m = JSON.parse(e.data); } catch { return; }
    if (m.t === "devices") onDevices(m.devices || []);
    else if (m.t === "cmd" && m.cmd) execute(m.cmd);
    else if (m.t === "error") notices.set(m.message);
  };
  sock.onclose = (e) => {
    console.info(`Tune Connect closed (${e.code}${e.reason ? ": " + e.reason : ""})`);
    if (ws !== sock) return;
    ws = null;
    connected.set(false);
    devices.set([]);
    target.set(null);
    playingBefore = new Set();
    if (e.code === 4401) accessToken(true).catch(() => {});
    if (e.code !== 4009) schedule();    // 4009: this computer connected again elsewhere (a second window)
  };
}

function schedule() {
  if (stopped) return;
  setTimeout(open, backoff);
  backoff = Math.min(backoff * 2, 30_000);
}

export async function startConnect() {
  if (!stopped) return;
  stopped = false;
  try { deviceName.set((await window.tune.device()).name || "This computer"); } catch {}
  open();
}

export function stopConnect() {
  stopped = true;
  ws?.close(1000, "Signed out");
  ws = null;
  connected.set(false); devices.set([]); target.set(null);
}

/**
 * Moves playback to [id] (null = this computer), like Spotify's Connect menu: what plays now, wherever it is,
 * continues there from the same moment, and the device it left pauses.
 */
export function transferTo(id: string | null) {
  const t = target.get();
  const sourceId = t?.device.id ?? null;
  if (id === sourceId) return;
  const src: View = t ? remoteView(t) : localView();
  const songs = src.song ? [src.song, ...src.queue] : null;
  if (id === null) {
    target.set(null);
    if (songs && sourceId) {
      P.play(songs, 0, { shuffle: false, contextName: src.contextName, contextId: src.contextId, positionMs: src.positionMs });
      sendCommand(sourceId, { action: "pause" });
    }
    return;
  }
  const dest = devices.get().find((d) => d.id === id);
  if (!dest) return;
  if (songs) {
    sendCommand(id, { action: "load", songs: songs.map(clean), index: 0, positionMs: Math.round(src.positionMs), play: true,
      contextName: src.contextName, contextId: src.contextId });
    if (sourceId) sendCommand(sourceId, { action: "pause" }); else P.pause();
  }
  target.set({ device: dest, receivedAt: Date.now() });
}
