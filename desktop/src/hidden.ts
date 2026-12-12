// Navidrome ids of the songs you hid (kept apart from follows.ts so the player can use it without an import cycle).
import { Store } from "./store";

/** Hidden songs are dimmed in lists and skipped when a list, radio, Autoplay or Smart Shuffle plays. */
export const hidden = new Store<Set<string>>(new Set());

/** [songs] without the hidden ones, except the one at [index] (you chose that one), and where it ends up. */
export function withoutHidden<T extends { id: string }>(songs: T[], index = 0, ids?: Set<string>): { songs: T[]; index: number } {
  const h = ids ?? hidden.get();
  if (!h.size) return { songs, index: Math.max(0, index) };
  const keep = songs.map((s, i) => i === index || !h.has(s.id));
  const out = songs.filter((_, i) => keep[i]);
  if (!out.length) return { songs, index: Math.max(0, index) };
  return { songs: out, index: index < 0 ? 0 : keep.slice(0, index).filter(Boolean).length };
}

