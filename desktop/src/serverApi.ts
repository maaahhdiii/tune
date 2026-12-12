// Your server's tools on the PC (the phone has them in Profile → Your server): Missing music, Downloads, playlist
// import, Spotify sync and the server's settings. Types follow sync-api's JSON; labels match the phone's.
import { sync, uploadSync } from "./api";

export interface MatchCandidate { song_id: string; title?: string; artist?: string; album?: string; score: number }
export interface MissingTrack {
  spotifyId: string; title: string; artists: string[]; album?: string | null; image?: string | null; durationMs?: number | null;
  liked: boolean; state: string; detail?: string | null; playable: boolean; confidence?: number | null; method?: string | null;
  candidates: MatchCandidate[]; songId?: string | null; albumKey?: string | null;
}
export interface MissingAlbum {
  key: string; artist: string; album?: string | null; image?: string | null; tracks: number; missing: number; liked: number;
  states: Record<string, number>; state: string; spotifyAlbumId?: string | null;
}
export interface MissingArtist {
  key: string; artist: string; image?: string | null; tracks: number; missing: number; liked: number; albumCount: number;
  states: Record<string, number>; state: string;
}
export interface Page<T> { total: number; items: T[] }
export interface MissingSummary {
  tracks: number; states: Record<string, number>; matched: number; missing: number; duplicates: number;
  librarySongs: number; missingAlbums: number; source?: string | null;
}
export interface SongJob {
  id: number; spotifyId?: string | null; title: string; artists: string[]; album?: string | null; status: string; source: string;
  sources: string[]; message?: string | null; progress?: number | null; tried: { source: string; result: string; message?: string | null }[];
  format?: string | null; origin?: string | null; updatedAt?: string | null;
}
export interface SongsSummary {
  counts: Record<string, number>; auto: boolean; perHour: number; startedLastHour: number; order: string[]; enabled: string[];
  soulseekPrefer: string; soulseek: { configured: boolean; connected: boolean; loggedIn: boolean }; freeGb?: number | null;
  youtubePaused: boolean;
}
export interface ServerSettings {
  syncIntervalHours: number; nextSync?: string | null; songsAuto: boolean; songsPerHour: number; songSources: string[];
  songSourcesEnabled: string[]; soulseekPrefer: string;
}
export interface SyncStatus {
  connected: boolean; account?: { name?: string | null } | null; running: boolean; next_run?: string | null;
  last_run?: { status?: string | null; started_at?: string | null; finished_at?: string | null; error?: string | null } | null;
  counts: { playlists?: number; tracks?: number; liked?: number };
}
export interface ImportedPlaylist {
  name: string; playlistId?: string | null; action: string; tracks: number; newTracks: number; duplicatesRemoved: number;
  skipped: number; reason?: string | null;
}
export interface FileImportResult { format?: string | null; playlists: ImportedPlaylist[] }
export interface ImportHistory { id: number; file_name: string; format: string; playlists: number; tracks: number; imported_at: string }
export interface RequestResult { queued: number; alreadyQueued: number; note?: string | null }

// ---------------------------------------------------------------- calls

const qs = (p: Record<string, string | number | boolean | null | undefined>) =>
  Object.entries(p).filter(([, v]) => v !== undefined && v !== null && v !== "" && v !== false)
    .map(([k, v]) => `${k}=${encodeURIComponent(String(v))}`).join("&");

export const missingSummary = () => sync<MissingSummary>("missing/summary");
export const missingTracks = (p: { state?: string | null; q?: string; liked?: boolean; album?: string | null; offset?: number }) =>
  sync<Page<MissingTrack>>(`missing/tracks?${qs({ state: p.state, q: p.q, liked: p.liked, album: p.album, only_missing: !p.state, limit: 100, offset: p.offset ?? 0 })}`);
export const missingAlbums = (q: string, offset = 0) => sync<Page<MissingAlbum>>(`missing/albums?${qs({ q, limit: 100, offset })}`);
export const missingArtists = (q: string, offset = 0) => sync<Page<MissingArtist>>(`missing/artists?${qs({ q, limit: 100, offset })}`);
export const decide = (spotifyId: string, songId: string, decision: "approve" | "reject") =>
  sync<{ saved: boolean; rematching: boolean }>(`missing/tracks/${encodeURIComponent(spotifyId)}/decision`, { method: "POST", body: { songId, decision } });

export const songsSummary = () => sync<SongsSummary>("songs/summary");
export const songJobs = (status: string, limit = 100) => sync<SongJob[]>(`songs/jobs?${qs({ status, limit })}`);
export const requestSongs = (kind: "track" | "album", id: string, sources?: string[]) =>
  sync<RequestResult>("songs/requests", { method: "POST", body: { kind, id, sources } });
export const songLink = (url: string, spotifyId?: string | null) => sync<SongJob>("songs/links", { method: "POST", body: { url: url.trim(), spotifyId } });
export const retrySong = (id: number, sources?: string[]) => sync<SongJob>(`songs/jobs/${id}/retry`, { method: "POST", body: { sources } });
export const cancelSong = (id: number, deleteFile = false) =>
  sync<{ cancelled: boolean; fileDeleted: boolean }>(`songs/jobs/${id}?${qs({ deleteFile })}`, { method: "DELETE" });

export const syncStatus = () => sync<SyncStatus>("status");
export const syncNow = () => sync<{ started: boolean; reason?: string | null }>("now", { method: "POST" });
export const matchNow = () => sync<{ started: boolean; reason?: string | null }>("library/match", { method: "POST" });
export const serverSettings = () => sync<ServerSettings>("settings");
export const putServerSettings = (v: Partial<Pick<ServerSettings, "syncIntervalHours" | "songsAuto" | "songsPerHour" | "songSources" | "soulseekPrefer">>) =>
  sync<ServerSettings>("settings", { method: "PUT", body: v });

export const importLink = (url: string) =>
  sync<{ status?: string | null; reason?: string | null; playlistId?: string | null; name?: string | null }>("library/playlists/link", { method: "POST", body: { url: url.trim() } });
export const importHistory = () => sync<ImportHistory[]>("library/imports");
export async function importFile(file: { name: string; type: string; data: Uint8Array }): Promise<FileImportResult> {
  const boundary = "----TuneForm" + Math.random().toString(36).slice(2);
  return uploadSync<FileImportResult>("library/imports", multipart([{ name: "file", file }], boundary),
    `multipart/form-data; boundary=${boundary}`, "POST");
}

/** A multipart/form-data body (what a browser form sends), for the server's file upload. */
export function multipart(parts: { name: string; value?: string; file?: { name: string; type: string; data: Uint8Array } }[], boundary: string): Uint8Array {
  const enc = new TextEncoder();
  const chunks: Uint8Array[] = [];
  const quote = (s: string) => s.replace(/[\r\n"]/g, (c) => (c === '"' ? "%22" : " "));
  for (const p of parts) {
    let head = `--${boundary}\r\nContent-Disposition: form-data; name="${quote(p.name)}"`;
    if (p.file) head += `; filename="${quote(p.file.name)}"\r\nContent-Type: ${p.file.type || "application/octet-stream"}`;
    chunks.push(enc.encode(head + "\r\n\r\n"), p.file ? p.file.data : enc.encode(p.value ?? ""), enc.encode("\r\n"));
  }
  chunks.push(enc.encode(`--${boundary}--\r\n`));
  const out = new Uint8Array(chunks.reduce((n, c) => n + c.length, 0));
  let at = 0;
  for (const c of chunks) { out.set(c, at); at += c.length; }
  return out;
}

// ---------------------------------------------------------------- labels (the phone's wording)

export type Tone = "accent" | "amber" | "red" | "muted" | "faint" | "text";

/** A song's or album's state as the server reports it. Only "in_library" is ever called playable. */
export function stateLabel(state: string): [string, Tone] {
  switch (state) {
    case "in_library": return ["In your library", "accent"];
    case "needs_review": return ["Needs your review", "amber"];
    case "searching": return ["Searching Soulseek / YouTube", "text"];
    case "downloading": return ["Downloading", "text"];
    case "imported": return ["Downloaded · not matched", "amber"];
    case "unavailable": return ["Not found", "muted"];
    case "failed": return ["Failed", "red"];
    case "missing": case "not_checked": return ["Not downloaded", "faint"];
    case "queued": return ["Waiting to download", "muted"];
    case "scanning": return ["Downloaded · scanning", "accent"];
    default: return [state.replace(/_/g, " "), "muted"];
  }
}

const srcName = (s: string) => (s === "youtube" ? "YouTube" : "Soulseek");

export function jobLabel(j: SongJob): [string, Tone] {
  const src = srcName(j.source);
  switch (j.status) {
    case "queued": return [`Waiting · ${src}`, "muted"];
    case "searching": return [`Searching ${src}`, "accent"];
    case "downloading": return [`Downloading from ${src}`, "accent"];
    case "done": return [`Saved from ${src}` + (j.format ? ` · ${j.format.toUpperCase()}` : ""), "accent"];
    case "not_found": return ["Not found", "muted"];
    case "failed": return ["Failed", "red"];
    case "cancelled": return ["Cancelled", "faint"];
    default: return [j.status, "muted"];
  }
}

export const sourcesLabel = (sources?: string[] | null) => (sources?.length ? sources.map(srcName).join(", then ") : "Soulseek, then YouTube");

/** States where downloading the song itself makes sense (not playable, not waiting on a review or a download). */
export const canGetSong = (state: string) => !["in_library", "needs_review", "queued", "searching", "downloading", "scanning"].includes(state);
export const IN_PROGRESS = ["queued", "searching", "downloading", "scanning"];

/** Songs of the album that Download would get (missing ones not in review or already on their way). */
export function albumDownloadable(a: MissingAlbum): number {
  if (!a.album) return 0;
  return Math.max(0, a.missing - (a.states.needs_review ?? 0) - IN_PROGRESS.reduce((n, s) => n + (a.states[s] ?? 0), 0));
}

export const isYoutubeLink = (url: string) =>
  /^https?:\/\/(www\.|m\.|music\.)?(youtube\.com\/(watch\?\S*v=|shorts\/)|youtu\.be\/)[\w-]{11}\S*$/.test(url.trim());

export function confidenceLabel(confidence?: number | null, method?: string | null): string | null {
  if (!confidence || confidence <= 0) return null;
  const how: Record<string, string> = { isrc: "same ISRC", musicbrainz: "same MusicBrainz recording", exact: "exact title, artist and album",
    normalized: "same title and artist", fuzzy: "similar title", user: "confirmed by you" };
  return [`${Math.floor(confidence * 100)}%`, method ? how[method] ?? method : null].filter(Boolean).join(" · ");
}

export function intervalLabel(hours: number): string {
  if (hours === 1) return "Every hour";
  if (hours === 24) return "Every day";
  if (hours % 24 === 0) return `Every ${hours / 24} days`;
  return `Every ${hours} hours`;
}
export const SYNC_INTERVALS = [1, 3, 6, 12, 24];
export const PACES = [10, 20, 40, 80];

/** "5 min ago", "in 2 h", or a date: for sync times. */
export function relTime(iso: string | null | undefined, now = Date.now()): string | null {
  const t = iso ? Date.parse(iso) : NaN;
  if (Number.isNaN(t)) return null;
  const d = Math.round((t - now) / 60000);
  const abs = Math.abs(d);
  const span = abs < 1 ? "now" : abs < 60 ? `${abs} min` : abs < 48 * 60 ? `${Math.round(abs / 60)} h` : `${Math.round(abs / 1440)} days`;
  if (span === "now") return "just now";
  return d < 0 ? `${span} ago` : `in ${span}`;
}
