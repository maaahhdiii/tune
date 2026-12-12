// What you listen to on this computer, sent to the server (POST /library/listens) for Your stats and Made for you.
// A song counts after 30 s of listening; nothing is kept in a private session. Unsent listens wait in
// localStorage (offline) and go with the next ones.
import { sync, type Song } from "./api";

const KEY = "tune.listens.pending";
const MIN_MS = 30_000;
interface Pending { songId: string; title?: string; artist?: string; artistId?: string; album?: string; albumId?: string; genre?: string; coverArt?: string; listenedMs: number; playedAt: string }

let cur: { song: Song; at: string; ms: number; last: number } | null = null;
let sending = false;

const pending = (): Pending[] => { try { return JSON.parse(localStorage.getItem(KEY) || "[]"); } catch { return []; } };
const store = (p: Pending[]) => { try { localStorage.setItem(KEY, JSON.stringify(p.slice(-2000))); } catch { /* full */ } };

/** Called with every time update of the playing song. */
export function trackListen(song: Song | undefined, playing: boolean, isPrivate: boolean) {
  const now = performance.now();
  if (!song || cur?.song.id !== song.id) {
    finish();
    cur = song && !isPrivate ? { song, at: new Date().toISOString(), ms: 0, last: now } : null;
    return;
  }
  if (isPrivate) { cur = null; return; }
  const dt = now - cur.last;
  cur.last = now;
  if (playing && dt > 0 && dt < 2000) cur.ms += dt;      // time updates come about 4 times a second
}

/** The song ended or changed: keep it if it was listened to long enough. */
export function finish() {
  const c = cur;
  cur = null;
  if (!c || c.ms < MIN_MS) return;
  const s = c.song;
  store([...pending(), { songId: s.id, title: s.title, artist: s.artist, artistId: s.artistId, album: s.album, albumId: s.albumId,
    genre: s.genre, coverArt: s.coverArt, listenedMs: Math.round(c.ms), playedAt: c.at }]);
  void send();
}

export async function send() {
  if (sending) return;
  const list = pending();
  if (!list.length) return;
  sending = true;
  try {
    const batch = list.slice(0, 200);
    await sync("library/listens", { method: "POST", body: { listens: batch, device: "desktop" } });
    store(pending().slice(batch.length));
  } catch { /* offline or an older server: try again with the next one */ }
  sending = false;
}

if (typeof window !== "undefined" && typeof window.addEventListener === "function") window.addEventListener("beforeunload", finish);
