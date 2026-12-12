// Offline downloads on this computer, like Spotify's: turn Download on for a playlist, album or Liked Songs and
// its songs are saved (the original files, from Navidrome's /rest/download) and play without the server.
// The files live in the app's folder (electron/main.cjs); the list of what you keep is in localStorage.
import { songOf, subsonicUrl, type Song, type SpTrack } from "./api";
import { Store } from "./store";

export interface Kept { key: string; name: string; image?: string; kind: string; tracks: SpTrack[]; at: number }

const KEY = "tune.offline";
const bridge = () => window.tune?.offline;
export const offlineAvailable = () => !!bridge();

/** What you keep downloaded, by library key (sp:playlist:<id>, sp:album:<id>, sp:liked:me, srv:playlist:<id>). */
export const kept = new Store<Record<string, Kept>>((() => { try { return JSON.parse(localStorage.getItem(KEY) || "{}"); } catch { return {}; } })());
kept.subscribe(() => { try { localStorage.setItem(KEY, JSON.stringify(kept.get())); } catch { /* full: keep it in memory */ } });
/** Song id → bytes, for the songs saved on this computer. */
export const saved = new Store<Map<string, number>>(new Map());
/** Songs downloading now, and the ones that failed this session (tried again next start). */
export const active = new Store<Set<string>>(new Set());
const failed = new Set<string>();

export const offlineUrl = (id: string) => saved.get().has(id) ? `tune-offline://song/${encodeURIComponent(id)}` : null;
const songsOf = (k: Kept) => k.tracks.map(songOf).filter((s): s is Song => !!s);

export async function loadOffline() {
  const b = bridge();
  if (!b) return;
  try { saved.set(new Map(Object.entries(await b.list()))); } catch { return; }
  pump();
}

/** Turns Download on: saves [tracks] now and keeps following the list when it changes. */
export function keep(key: string, name: string, kind: string, tracks: SpTrack[], image?: string) {
  kept.set({ ...kept.get(), [key]: { key, name, kind, image, tracks: tracks.filter((t) => songOf(t)), at: Date.now() } });
  pump();
}

/** The list was loaded again: download what was added, remove what was taken out. */
export function refreshKept(key: string, tracks: SpTrack[]) {
  const k = kept.get()[key];
  if (!k) return;
  const next = tracks.filter((t) => songOf(t));
  const sig = (ts: SpTrack[]) => ts.map((t) => songOf(t)!.id).join(",");
  if (sig(next) === sig(k.tracks)) return;
  kept.set({ ...kept.get(), [key]: { ...k, tracks: next } });
  cleanUp();
  pump();
}

export function unkeep(key: string) {
  const all = { ...kept.get() };
  delete all[key];
  kept.set(all);
  cleanUp();
}

export async function removeAll() {
  kept.set({});
  await cleanUp();
}

/** Deletes saved songs that no kept list has any more. */
async function cleanUp() {
  const b = bridge();
  if (!b) return;
  const wanted = new Set(Object.values(kept.get()).flatMap((k) => songsOf(k).map((s) => s.id)));
  const drop = [...saved.get().keys()].filter((id) => !wanted.has(id));
  if (!drop.length) return;
  await b.remove(drop);
  const m = new Map(saved.get());
  drop.forEach((id) => m.delete(id));
  saved.set(m);
}

/** How far a kept list is: songs saved out of songs to save. */
export function progressOf(key: string, s = saved.get()): { done: number; total: number } | null {
  const k = kept.get()[key];
  if (!k) return null;
  const ids = songsOf(k).map((x) => x.id);
  return { done: ids.filter((id) => s.has(id)).length, total: ids.length };
}

const PARALLEL = 2;
function pump() {
  const b = bridge();
  if (!b) return;
  const busy = active.get();
  if (busy.size >= PARALLEL) return;
  const have = saved.get();
  const next = Object.values(kept.get()).sort((x, y) => x.at - y.at).flatMap(songsOf)
    .find((s) => !have.has(s.id) && !busy.has(s.id) && !failed.has(s.id));
  if (!next) return;
  active.set(new Set(busy).add(next.id));
  void b.save(next.id, subsonicUrl("download", { id: next.id })).then((r) => {
    if (r.bytes != null) { const m = new Map(saved.get()); m.set(next.id, r.bytes); saved.set(m); }
    else failed.add(next.id);
  }).catch(() => failed.add(next.id)).finally(() => {
    const a = new Set(active.get()); a.delete(next.id); active.set(a);
    pump();
  });
  pump();      // start the second one
}

export const totalBytes = (s = saved.get()) => [...s.values()].reduce((a, b) => a + b, 0);
