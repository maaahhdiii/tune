// Settings kept on this computer (like Spotify's Settings page): streaming quality and the equalizer.
import { Store } from "./store";

/** Streaming quality: the most kbps Navidrome sends (0 = the original file). */
export const QUALITIES = [
  { kbps: 0, label: "Very high", note: "original file" },
  { kbps: 320, label: "High", note: "320 kbps" },
  { kbps: 160, label: "Normal", note: "160 kbps" },
  { kbps: 96, label: "Low", note: "96 kbps" },
] as const;

/** The equalizer's bands (Hz), like Spotify's: bass on the left, treble on the right. */
export const EQ_BANDS = [60, 150, 400, 1000, 2400, 15000] as const;
export const EQ_MAX_DB = 12;
export const EQ_PRESETS: Record<string, number[]> = {
  Flat: [0, 0, 0, 0, 0, 0],
  "Bass booster": [6, 4, 1, 0, 0, 0],
  "Bass reducer": [-6, -4, -1, 0, 0, 0],
  Acoustic: [4, 3, 1, 1, 3, 3],
  Classical: [4, 3, -1, -1, 2, 4],
  Dance: [5, 3, 0, 1, 3, 2],
  "Hip-hop": [5, 4, 0, 1, -1, 2],
  Electronic: [4, 3, 0, -2, 2, 4],
  Pop: [-1, 1, 4, 4, 1, -1],
  Rock: [4, 2, -2, -1, 2, 4],
  "Treble booster": [0, 0, 0, 1, 4, 6],
  "Vocal booster": [-2, -1, 2, 4, 3, 1],
};

export interface Eq { on: boolean; gains: number[] }

function load<T>(key: string, fallback: T): T {
  try { const v = localStorage.getItem(key); return v ? { ...fallback, ...JSON.parse(v) } as T : fallback; } catch { return fallback; }
}
function persisted<T>(key: string, initial: T): Store<T> {
  const s = new Store<T>(initial);
  s.subscribe(() => { try { localStorage.setItem(key, JSON.stringify(s.get())); } catch {} });
  return s;
}

export const quality = persisted<{ kbps: number }>("tune.quality", load("tune.quality", { kbps: 0 }));
export const eq = persisted<Eq>("tune.eq", load("tune.eq", { on: false, gains: [...EQ_PRESETS.Flat] }));

/** Which preset the gains are, if any. */
export function presetOf(gains: number[]): string | null {
  return Object.entries(EQ_PRESETS).find(([, g]) => g.every((x, i) => x === gains[i]))?.[0] ?? null;
}

/** Playback, like Spotify's settings: autoplay, crossfade (seconds, 0 = off) and volume normalisation. */
export interface Playback { autoplay: boolean; crossfade: number; normalize: boolean }
export const CROSSFADE_MAX = 12;
export const playback = persisted<Playback>("tune.playback", load("tune.playback", { autoplay: true, crossfade: 0, normalize: true }));
