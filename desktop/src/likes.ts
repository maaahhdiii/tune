// Liked Songs: starred on your server, or in your Spotify Liked Songs (Tune reads Spotify, it can't change it).
import * as api from "./api";
import { notices } from "./connect";
import { Store } from "./store";

const stars = new Store<Set<string>>(new Set());
let spotifyLiked = new Set<string>();
export const likes = new Store<Set<string>>(new Set());
const publish = () => likes.set(new Set([...stars.get(), ...spotifyLiked]));

export async function loadLikes() {
  const [s, sp] = await Promise.all([api.starredIds().catch(() => new Set<string>()), api.spotifyLikedIds()]);
  spotifyLiked = sp; stars.set(s); publish();
}

export async function toggleLike(id: string) {
  const on = !likes.get().has(id);
  const next = new Set(stars.get()); if (on) next.add(id); else next.delete(id);
  stars.set(next); publish();
  if (!on && spotifyLiked.has(id)) notices.set("It's in your Spotify Liked Songs: remove it in Spotify");
  else notices.set(on ? "Added to Liked Songs" : "Removed from Liked Songs");
  try { await api.setStarred(id, on); } catch { loadLikes(); }
}

// ---------------------------------------------------------------- Your Library's "Recents" order

const STAMPS_KEY = "tune.libraryRecents";
/** When each library item was last opened or played from (ms), by library key (see util.libraryKey). */
export const stamps = new Store<Record<string, number>>((() => { try { return JSON.parse(localStorage.getItem(STAMPS_KEY) || "{}"); } catch { return {}; } })());
export function stamp(key: string | null | undefined) {
  if (!key) return;
  const next = { ...stamps.get(), [key]: Date.now() };
  stamps.set(next);
  try { localStorage.setItem(STAMPS_KEY, JSON.stringify(next)); } catch {}
}
