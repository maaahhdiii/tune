import { useEffect, useState } from "react";
import { Store, useStore } from "./store";

export function formatTime(ms: number): string {
  if (!isFinite(ms) || ms < 0) ms = 0;
  const s = Math.floor(ms / 1000);
  const h = Math.floor(s / 3600), m = Math.floor((s % 3600) / 60), sec = s % 60;
  return h > 0 ? `${h}:${String(m).padStart(2, "0")}:${String(sec).padStart(2, "0")}` : `${m}:${String(sec).padStart(2, "0")}`;
}

/** "26 h 7 min" / "47 min", like Spotify's playlist header. */
export function formatTotal(ms: number): string {
  const min = Math.round(ms / 60000);
  if (min < 60) return `${min} min`;
  return `${Math.floor(min / 60)} h ${min % 60} min`;
}

// ---------------------------------------------------------------- pages, with back and forward

export type Route =
  | { name: "home" }
  | { name: "search"; q: string }
  | { name: "playlist"; id: string }
  | { name: "album"; id: string }
  | { name: "artist"; id: string }
  | { name: "liked" }
  | { name: "new" }                       // What's New (the bell)
  | { name: "browse" }                    // Browse all: genres
  | { name: "genre"; id: string }
  | { name: "salbum"; id: string }        // an album on your server
  | { name: "splaylist"; id: string }     // a playlist made in Tune (on your server)
  | { name: "recents" }                   // recently played on this computer
  | { name: "lyrics" }
  | { name: "stems" }
  | { name: "settings" }
  | { name: "mix"; id: string }           // a Made for you mix
  | { name: "stats" }                     // Your stats
  | { name: "prompt"; q: string }         // a playlist from a sentence
  | { name: "missing" }                   // Missing music (your server's tools)
  | { name: "downloads" }                 // the server's song downloads
  | { name: "import" };                   // Import playlists

/** A page's id in Your Library and in "playing from" (so Recents can sort by both). */
export function libraryKey(r: Route): string | null {
  switch (r.name) {
    case "playlist": return `sp:playlist:${r.id}`;
    case "album": return `sp:album:${r.id}`;
    case "artist": return `sp:artist:${r.id}`;
    case "liked": return "sp:liked:me";
    case "splaylist": return `srv:playlist:${r.id}`;
    default: return null;
  }
}

/** "13 hours ago", "2 days ago", like Spotify's What's New. */
export function ago(iso: string | undefined, now = Date.now()): string {
  const t = iso ? Date.parse(iso) : NaN;
  if (!isFinite(t)) return "";
  const min = Math.max(0, Math.round((now - t) / 60000));
  if (min < 60) return min <= 1 ? "just now" : `${min} minutes ago`;
  const h = Math.round(min / 60);
  if (h < 24) return h === 1 ? "1 hour ago" : `${h} hours ago`;
  const d = Math.round(h / 24);
  if (d < 7) return d === 1 ? "yesterday" : `${d} days ago`;
  const w = Math.round(d / 7);
  if (d < 30) return w === 1 ? "1 week ago" : `${w} weeks ago`;
  return new Date(t).toLocaleDateString(undefined, { day: "numeric", month: "short", year: "numeric" });
}

interface History { stack: Route[]; at: number }
export const history = new Store<History>({ stack: [{ name: "home" }], at: 0 });

export const nav = {
  go(r: Route) {
    history.update((h) => {
      const cur = h.stack[h.at];
      if (JSON.stringify(cur) === JSON.stringify(r)) return h;
      // typing in the search box replaces the search page rather than piling up pages
      if (cur.name === "search" && r.name === "search") {
        const stack = [...h.stack.slice(0, h.at), r];
        return { stack, at: h.at };
      }
      const stack = [...h.stack.slice(0, h.at + 1), r];
      return { stack, at: stack.length - 1 };
    });
  },
  back() { history.update((h) => (h.at > 0 ? { ...h, at: h.at - 1 } : h)); },
  forward() { history.update((h) => (h.at < h.stack.length - 1 ? { ...h, at: h.at + 1 } : h)); },
};

export function useRoute(): Route {
  const h = useStore(history);
  return h.stack[h.at];
}

// ---------------------------------------------------------------- loading, with a cache for going back

const cache = new Map<string, unknown>();

export type Async<T> = { data?: T; error?: string; loading: boolean };

/** Forget cached pages whose key starts with [prefix] (after a change, e.g. a new playlist). */
export function invalidate(prefix: string) { for (const k of [...cache.keys()]) if (k.startsWith(prefix)) cache.delete(k); }

export function useAsync<T>(key: string | null, load: () => Promise<T>, reloadToken = 0): Async<T> {
  const [state, setState] = useState<Async<T>>(() => ({ data: key ? cache.get(key) as T | undefined : undefined, loading: !!key }));
  useEffect(() => {
    if (!key) { setState({ loading: false }); return; }
    let alive = true;
    const cached = cache.get(key) as T | undefined;
    setState({ data: cached, loading: true });
    load().then(
      (data) => { cache.set(key, data); if (alive) setState({ data, loading: false }); },
      (e) => { if (alive) setState({ data: cached, error: e?.message || String(e), loading: false }); },
    );
    return () => { alive = false; };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [key, reloadToken]);
  return state;
}

/** A steady colour for a page header, picked from its id (cover colours can't be read from other sites' images). */
const HEADER_COLORS = ["#5038a0", "#a0522d", "#1e5f74", "#7c2d4f", "#2e6b3a", "#6b4f1d", "#3b4fa0", "#8a2c2c", "#4a6b8a", "#6a3d8a"];
export function headerColor(id: string): string {
  let h = 0;
  for (const c of id) h = (h * 31 + c.charCodeAt(0)) | 0;
  return HEADER_COLORS[Math.abs(h) % HEADER_COLORS.length];
}
