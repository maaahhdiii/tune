// Talking to your Tune server: Navidrome's Subsonic API for playing, sync-api (/sync) for the Spotify-side library.
// Sign-in is the same as the phone's: the password never leaves this function, only md5(password + salt) is kept.

export interface Song {
  id: string;
  title: string;
  genre?: string;
  artist?: string;
  artistId?: string;
  album?: string;
  albumId?: string;
  coverArt?: string;
  duration?: number;     // seconds
  /** a Spotify cover URL to show instead of the server's (not part of the Connect protocol) */
  image?: string;
  /** added by Autoplay or Smart Shuffle, not by you (this computer only) */
  suggested?: "autoplay" | "smart";
}

export interface Session { server: string; username: string; salt: string; token: string }
interface Tokens { access: string; expiresAt: number; refresh: string; admin: boolean }

declare global {
  interface Window {
    tune: {
      setServer(url: string): Promise<boolean>;
      fetch(req: { url: string; method?: string; headers?: Record<string, string>; body?: string | Uint8Array; binary?: boolean }):
        Promise<{ status: number; body?: string; bytes?: Uint8Array; error?: string }>;
      md5(text: string): Promise<string>;
      device(): Promise<{ name: string; platform: string }>;
      offline?: {
        list(): Promise<Record<string, number>>;
        save(id: string, url: string): Promise<{ bytes?: number; error?: string }>;
        remove(ids: string[]): Promise<boolean>;
      };
      mini?: {
        open(): Promise<void>; close(): Promise<void>;
        send(state: unknown): void; onCommand(cb: (cmd: { cmd: string; value?: number }) => void): void; onOpen(cb: (open: boolean) => void): void;
        command(cmd: { cmd: string; value?: number }): void; onState(cb: (state: any) => void): void;
      };
    };
  }
}

const SESSION_KEY = "tune.session";
const TOKENS_KEY = "tune.tokens";

export class ApiError extends Error {
  constructor(message: string, public status = 0) { super(message); }
}

export function normalizeServer(input: string): string | null {
  let s = input.trim();
  if (!s) return null;
  if (!/^https?:\/\//i.test(s)) s = "https://" + s;
  try {
    const u = new URL(s);
    if (!u.hostname) return null;
    return (u.origin + u.pathname).replace(/\/+$/, "");
  } catch { return null; }
}

function randomHex(bytes: number): string {
  const a = new Uint8Array(bytes);
  crypto.getRandomValues(a);
  return Array.from(a, (b) => b.toString(16).padStart(2, "0")).join("");
}

let session: Session | null = load<Session>(SESSION_KEY);
let tokens: Tokens | null = load<Tokens>(TOKENS_KEY);

function load<T>(key: string): T | null {
  try { const v = localStorage.getItem(key); return v ? JSON.parse(v) as T : null; } catch { return null; }
}
function store(key: string, v: unknown) {
  if (v == null) localStorage.removeItem(key); else localStorage.setItem(key, JSON.stringify(v));
}

export const getSession = () => session;
export const isAdmin = () => !!tokens?.admin;

export async function restore(): Promise<boolean> {
  if (!session) return false;
  await window.tune.setServer(session.server);
  return true;
}

async function http(url: string, init: { method?: string; headers?: Record<string, string>; body?: string | Uint8Array; binary?: boolean } = {}) {
  const r = await window.tune.fetch({ url, ...init });
  if (r.status === 0) throw new ApiError(r.error?.includes("net::") ? "Can't reach your server. Is Tailscale on?" : (r.error || "Network error"));
  return r;
}

// ---------------------------------------------------------------- Subsonic (Navidrome)

function authParams(s: Session): URLSearchParams {
  return new URLSearchParams({ u: s.username, t: s.token, s: s.salt, v: "1.16.1", c: "TuneDesktop", f: "json" });
}

export function subsonicUrl(endpoint: string, params: Record<string, string | number | string[] | undefined> = {}): string {
  const s = session!;
  const q = authParams(s);
  // an array repeats the parameter (songId=1&songId=2), as the Subsonic API expects
  for (const [k, v] of Object.entries(params)) {
    if (Array.isArray(v)) v.forEach((x) => q.append(k, x));
    else if (v !== undefined) q.append(k, String(v));
  }
  return `${s.server}/rest/${endpoint}?${q}`;
}

export async function subsonic<T = any>(endpoint: string, params: Record<string, string | number | string[] | undefined> = {}): Promise<T> {
  const r = await http(subsonicUrl(endpoint, params));
  const data = JSON.parse(r.body || "{}")["subsonic-response"];
  if (!data || data.status !== "ok") {
    throw new ApiError(data?.error?.code === 40 ? "Wrong username or password" : (data?.error?.message || "Server error"), r.status);
  }
  return data as T;
}

/** maxBitRate 0 = the original file (Settings → Streaming quality). */
export const streamUrl = (id: string, maxBitRate = 0) => subsonicUrl("stream", { id, maxBitRate: maxBitRate || undefined });
export const coverUrl = (id: string | undefined, size = 300) => id ? subsonicUrl("getCoverArt", { id, size }) : undefined;
export const artOf = (s: Song | undefined, size = 300) => s?.image || coverUrl(s?.coverArt, size);

// ---------------------------------------------------------------- sign in / out

export async function signIn(serverInput: string, username: string, password: string): Promise<void> {
  const server = normalizeServer(serverInput);
  if (!server) throw new ApiError("Enter your server's address, like music.your-tailnet.ts.net");
  if (!(await window.tune.setServer(server))) throw new ApiError("That server address isn't valid");
  const salt = randomHex(8);
  const token = await window.tune.md5(password + salt);
  const s: Session = { server, username: username.trim(), salt, token };
  const prev = session;
  session = s;
  try {
    await subsonic("ping");
    tokens = null;
    await issueTokens();
  } catch (e) {
    session = prev;
    throw e;
  }
  store(SESSION_KEY, s);
}

export function signOut() {
  const t = tokens, s = session;
  if (t && s) http(`${s.server}/sync/auth/logout`, { method: "POST", headers: { Authorization: `Bearer ${t.access}` } }).catch(() => {});
  session = null; tokens = null;
  store(SESSION_KEY, null); store(TOKENS_KEY, null);
}

// ---------------------------------------------------------------- Tune server tokens (sync-api)

async function exchange(path: string, body: unknown): Promise<Tokens> {
  const s = session!;
  const r = await http(`${s.server}/sync/${path}`, {
    method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(body),
  });
  if (r.status !== 200) {
    if (path === "auth/refresh") { tokens = null; store(TOKENS_KEY, null); }
    throw new ApiError(r.status === 401 ? "Your Tune server didn't accept the sign-in" :
      r.status === 429 ? "Too many sign-in attempts. Try again in a few minutes" : `Tune server sign-in failed (${r.status})`, r.status);
  }
  const j = JSON.parse(r.body || "{}");
  const t: Tokens = { access: j.accessToken, refresh: j.refreshToken, expiresAt: Date.now() + (j.expiresIn ?? 900) * 1000, admin: !!j.admin };
  tokens = t; store(TOKENS_KEY, t);
  return t;
}

const issueTokens = () => exchange("auth/token", { username: session!.username, token: session!.token, salt: session!.salt });

let pending: Promise<Tokens> | null = null;
/** A valid access token (refreshed a minute before it expires). */
export async function accessToken(force = false): Promise<string> {
  if (!force && tokens && Date.now() < tokens.expiresAt - 60_000) return tokens.access;
  if (!pending) {
    pending = (async () => {
      try { if (tokens) return await exchange("auth/refresh", { refreshToken: tokens.refresh }); } catch { /* issue a new one */ }
      return await issueTokens();
    })().finally(() => { pending = null; });
  }
  return (await pending).access;
}

export async function sync<T = any>(path: string, init: { method?: string; body?: unknown } = {}): Promise<T> {
  const s = session!;
  const call = async (token: string) => http(`${s.server}/sync/${path}`, {
    method: init.method || "GET",
    headers: { Authorization: `Bearer ${token}`, ...(init.body ? { "Content-Type": "application/json" } : {}) },
    body: init.body ? JSON.stringify(init.body) : undefined,
  });
  let r = await call(await accessToken());
  if (r.status === 401) r = await call(await accessToken(true));
  if (r.status < 200 || r.status >= 300) {
    let msg = `Server error (${r.status})`;
    try { msg = JSON.parse(r.body || "{}").detail || msg; } catch {}
    throw new ApiError(msg, r.status);
  }
  return JSON.parse(r.body || "null") as T;
}

/** Sends raw bytes (a picture) to sync-api. */
export async function uploadSync<T = any>(path: string, data: Uint8Array, type: string, method = "PUT"): Promise<T> {
  const s = session!;
  const call = async (token: string) => http(`${s.server}/sync/${path}`, { method, headers: { Authorization: `Bearer ${token}`, "Content-Type": type }, body: data });
  let r = await call(await accessToken());
  if (r.status === 401) r = await call(await accessToken(true));
  if (r.status < 200 || r.status >= 300) {
    let msg = `Server error (${r.status})`;
    try { msg = JSON.parse(r.body || "{}").detail || msg; } catch {}
    throw new ApiError(msg, r.status);
  }
  return JSON.parse(r.body || "null") as T;
}

/** Raw bytes from sync-api (the mixer's stem audio). */
export async function syncBytes(path: string): Promise<ArrayBuffer> {
  const s = session!;
  const call = async (token: string) => http(`${s.server}/sync/${path}`, { headers: { Authorization: `Bearer ${token}` }, binary: true });
  let r = await call(await accessToken());
  if (r.status === 401) r = await call(await accessToken(true));
  if (r.status < 200 || r.status >= 300 || !r.bytes) throw new ApiError(`Server error (${r.status})`, r.status);
  const b = r.bytes;
  return b.buffer.slice(b.byteOffset, b.byteOffset + b.byteLength) as ArrayBuffer;
}

/** The WebSocket address of Tune Connect, signed in. */
export async function connectUrl(id: string, name: string): Promise<string> {
  const s = session!;
  const q = new URLSearchParams({ token: await accessToken(), id, name, kind: "computer" });
  return `${s.server.replace(/^http/, "ws")}/sync/connect/ws?${q}`;
}

// ---------------------------------------------------------------- the Spotify-side library (sync-api shapes)

export interface LocalSong { id: string; title?: string; artist?: string; album?: string; albumId?: string; artistId?: string; coverArt?: string; duration?: number }
export interface SpTrack {
  spotifyId: string; title: string; artists: string[]; album?: string; spotifyAlbumId?: string; durationMs?: number;
  image?: string; liked?: boolean; playable?: boolean; local?: LocalSong | null; artistIds?: string[];
  /** in_library | missing | queued | searching | downloading | scanning | imported | unavailable | failed ... */
  state?: string;
}
export interface SpPlaylist { spotifyId: string; name: string; description?: string; owner?: string; image?: string; total?: number; playable?: number; tracks?: SpTrack[];
  /** library | link | file | catalog (someone else's playlist found with search) */
  source?: string; contentsReason?: string }
export interface SpAlbum { spotifyId: string; name: string; artists: string[]; image?: string; year?: string; totalTracks?: number; albumType?: string; playableTracks?: number; tracks?: SpTrack[] }
export interface SpArtist { followed?: boolean; spotifyId: string; name: string; image?: string; genres?: string[]; tracks?: SpTrack[]; albums?: SpAlbum[]; local?: { tracks?: number } | null }
export interface HomeFeed { recentlyPlayed: SpTrack[]; playlists: SpPlaylist[]; albums: SpAlbum[]; artists: SpArtist[]; liked: { total: number; playable: number } }
export interface SearchResult { query: string; tracks: SpTrack[]; albums: SpAlbum[]; artists: SpArtist[]; playlists: SpPlaylist[]; catalogError?: string; next?: number | null }

/** The server song behind a Spotify track, ready to play (null when it isn't on your server). */
export function songOf(t: SpTrack): Song | null {
  const l = t.local;
  if (!l || t.playable === false) return null;
  return {
    id: l.id, title: l.title || t.title, artist: l.artist || t.artists.join(", "), artistId: l.artistId,
    album: l.album || t.album, albumId: l.albumId, coverArt: l.coverArt,
    duration: l.duration ?? (t.durationMs ? Math.round(t.durationMs / 1000) : undefined), image: t.image,
  };
}

export const library = {
  home: () => sync<HomeFeed>("library/home"),
  playlists: () => sync<SpPlaylist[]>("library/spotify/playlists"),
  albums: () => sync<SpAlbum[]>("library/spotify/albums"),
  artists: () => sync<SpArtist[]>("library/spotify/artists"),
  playlist: (id: string) => sync<SpPlaylist>(`library/spotify/playlists/${encodeURIComponent(id)}`),
  album: (id: string) => sync<SpAlbum>(`library/spotify/albums/${encodeURIComponent(id)}`),
  artist: (id: string) => sync<SpArtist>(`library/spotify/artists/${encodeURIComponent(id)}`),
  async liked(): Promise<{ total: number; items: SpTrack[] }> {
    const first = await sync<{ total: number; items: SpTrack[] }>("library/spotify/liked?limit=500&offset=0");
    const items = [...first.items];
    while (items.length < first.total && items.length < 5000) {
      const page = await sync<{ items: SpTrack[] }>(`library/spotify/liked?limit=500&offset=${items.length}`);
      if (!page.items.length) break;
      items.push(...page.items);
    }
    return { total: first.total, items };
  },
  search: (q: string, offset = 0) => sync<SearchResult>(`library/search?q=${encodeURIComponent(q)}&offset=${offset}`),
  /** Saves a Spotify playlist (yours or someone else's public one) as a playlist on your server. */
  savePlaylist: (id: string) =>
    sync<{ playlistId: string; matched: number; total: number }>(`library/spotify/playlists/${encodeURIComponent(id)}/import`, { method: "POST" }),
  /** Gets songs that aren't on the server yet (Soulseek, then YouTube). Admins only. */
  requestSongs: (kind: "track" | "playlist" | "album", id: string) =>
    sync<{ queued: number; alreadyQueued: number; note?: string | null }>("songs/requests", { method: "POST", body: { kind, id } }),
};

/** Songs Tune can still get onto the server (same rule as the phone app). */
export const canDownload = (t: SpTrack) => ["missing", "not_checked", "unavailable", "failed", "imported"].includes(t.state ?? "");

// ---------------------------------------------------------------- likes and scrobbles (Navidrome)

export async function starredIds(): Promise<Set<string>> {
  const r = await subsonic<any>("getStarred2");
  return new Set<string>((r.starred2?.song || []).map((s: any) => s.id));
}
/** Server song ids of your Spotify Liked Songs (Tune reads Spotify, it can't change it). */
export async function spotifyLikedIds(): Promise<Set<string>> {
  try { return new Set((await sync<{ ids: string[] }>("library/spotify/liked/ids")).ids); } catch { return new Set(); }
}
export const setStarred = (id: string, on: boolean) => subsonic(on ? "star" : "unstar", { id });
export const scrobble = (id: string, submission: boolean) =>
  subsonic("scrobble", { id, submission: String(submission), time: Date.now() }).catch(() => {});
