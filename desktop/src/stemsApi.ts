// The instrument mixer's side of sync-api (/sync/stems, see services/sync-api/app/stems.py), and the pure
// rules the mixer follows (solo/mute, which chunk plays when). The audio itself is in stemEngine.ts.
import { sync, syncBytes } from "./api";

export const STEMS = ["vocals", "drums", "bass", "guitar", "piano", "other"] as const;
export type StemName = typeof STEMS[number];

export const STEM_LABEL: Record<StemName, string> = {
  vocals: "Vocals", drums: "Drums", bass: "Bass", guitar: "Guitar", piano: "Piano", other: "Other",
};
/** What "other" holds: everything the model has no stem for (strings, synths, brass, ...). */
export const STEM_HINT: Record<StemName, string> = {
  vocals: "Lead and backing voices", drums: "Kit and percussion", bass: "Bass guitar and synth bass",
  guitar: "Electric and acoustic guitars", piano: "Piano and keys", other: "Everything else: strings, synths, brass, effects",
};
/** A stem quieter than this over the whole song was barely found in it (shown, honestly, as such). */
export const QUIET_DB = -50;
export const VOL_MAX = 1.5;
export const EQ_DB = 12;

export interface StemEq { low: number; mid: number; high: number }
export interface StemSetting { on: boolean; vol: number; mute: boolean; solo: boolean; eq: StemEq }
export interface MixSettings { version: 1; enabled: boolean; master: number; stems: Record<StemName, StemSetting> }

export interface Manifest {
  version: number; hash: string; model: string; sampleRate: number; duration: number;
  chunkSeconds: number; padSeconds: number; chunks: number; format: string;
  stems: { name: StemName; levelDb: number }[];
}
export type StemState = "none" | "queued" | "processing" | "completed" | "failed" | "cancelled";
export interface SongStems {
  state: StemState; progress?: number; message?: string | null; jobId?: number;
  hash?: string; manifest?: Manifest; available: boolean; reason?: string | null;
}
export interface StemsStatus {
  enabled: boolean; available: boolean; reason: string | null; stems: StemName[]; queued: number; processing: number;
  worker: { online: boolean; model?: string; seenAt?: string; threads?: number; memLimitMb?: number | null; peakMb?: number; secondsPerMinute?: number; blocked?: string | null; waiting?: string | null; busy?: number | null };
}
export interface Preset { name: string; settings: MixSettings }
export interface StemCacheSet { hash: string; model: string; bytes: number; songs: string[]; title?: string | null; artist?: string | null; createdAt: string; usedAt: string }
export interface StemJob { id: number; song_id: string; title?: string | null; artist?: string | null; status: StemState; progress: number; message?: string | null; requested_by: string; created_at: string; finished_at?: string | null; peak_mb?: number | null; seconds?: number | null }

// ---------------------------------------------------------------- server calls

const enc = encodeURIComponent;
export const stemsApi = {
  status: () => sync<StemsStatus>("stems/status"),
  setEnabled: (enabled: boolean) => sync<StemsStatus>("stems/settings", { method: "PUT", body: { enabled } }),
  song: (id: string) => sync<SongStems>(`stems/song/${enc(id)}`),
  split: (id: string, title?: string, artist?: string) => sync<SongStems>(`stems/song/${enc(id)}`, { method: "POST", body: { title, artist } }),
  cancel: (id: string) => sync<SongStems>(`stems/song/${enc(id)}/job`, { method: "DELETE" }),
  chunk: (hash: string, stem: StemName, i: number) => syncBytes(`stems/file/${hash}/${stem}_${i}.opus`),
  mix: (id: string) => sync<{ saved: boolean; settings: MixSettings }>(`stems/mix/${enc(id)}`),
  saveMix: (id: string, s: MixSettings) => sync<{ saved: boolean; settings: MixSettings }>(`stems/mix/${enc(id)}`, { method: "PUT", body: s }),
  forgetMix: (id: string) => sync<{ saved: boolean; settings: MixSettings }>(`stems/mix/${enc(id)}`, { method: "DELETE" }),
  presets: () => sync<{ presets: Preset[] }>("stems/presets"),
  savePreset: (name: string, s: MixSettings) => sync<{ presets: Preset[] }>(`stems/presets/${enc(name)}`, { method: "PUT", body: s }),
  deletePreset: (name: string) => sync<{ presets: Preset[] }>(`stems/presets/${enc(name)}`, { method: "DELETE" }),
  cache: () => sync<{ sets: StemCacheSet[]; bytes: number; diskFree: number | null }>("stems/cache"),
  deleteCache: (hash: string) => sync<{ sets: StemCacheSet[]; bytes: number; diskFree: number | null }>(`stems/cache/${hash}`, { method: "DELETE" }),
  jobs: () => sync<{ jobs: StemJob[] }>("stems/jobs"),
};

// ---------------------------------------------------------------- settings

export function defaultMix(): MixSettings {
  const stems = {} as Record<StemName, StemSetting>;
  for (const s of STEMS) stems[s] = { on: true, vol: 1, mute: false, solo: false, eq: { low: 0, mid: 0, high: 0 } };
  return { version: 1, enabled: true, master: 1, stems };
}

const clamp = (v: unknown, lo: number, hi: number, d: number) => {
  const x = typeof v === "number" ? v : Number(v);
  return Number.isFinite(x) ? Math.min(hi, Math.max(lo, x)) : d;
};

/** The same rules as the server's clean_mix: known stems, volume 0–150 %, EQ ±12 dB. */
export function cleanMix(d: any): MixSettings {
  const out = defaultMix();
  if (!d || typeof d !== "object") return out;
  out.enabled = d.enabled !== false;
  out.master = clamp(d.master, 0, VOL_MAX, 1);
  for (const s of STEMS) {
    const v = d.stems?.[s];
    if (!v || typeof v !== "object") continue;
    out.stems[s] = {
      on: v.on !== false, vol: clamp(v.vol, 0, VOL_MAX, 1), mute: !!v.mute, solo: !!v.solo,
      eq: { low: clamp(v.eq?.low, -EQ_DB, EQ_DB, 0), mid: clamp(v.eq?.mid, -EQ_DB, EQ_DB, 0), high: clamp(v.eq?.high, -EQ_DB, EQ_DB, 0) },
    };
  }
  return out;
}

/** The stems a split actually made, in the apps' order (the signal-processing splitter makes four). */
export const stemsIn = (man?: { stems: { name: string }[] } | null): StemName[] =>
  man ? STEMS.filter((s) => man.stems.some((x) => x.name === s)) : [...STEMS];

/** "vocals, drums, bass and other" */
export function stemList(names: readonly StemName[]): string {
  const l = names.map((s) => STEM_LABEL[s].toLowerCase());
  return l.length > 1 ? `${l.slice(0, -1).join(", ")} and ${l[l.length - 1]}` : l.join("");
}

/** How loud each stem plays: off or muted = silent; when any stem is soloed only soloed stems play. */
export function stemGains(m: MixSettings): Record<StemName, number> {
  const soloing = STEMS.some((s) => m.stems[s].solo && m.stems[s].on);
  const g = {} as Record<StemName, number>;
  for (const s of STEMS) {
    const x = m.stems[s];
    g[s] = !x.on || x.mute || (soloing && !x.solo) ? 0 : x.vol;
  }
  return g;
}

export const isDefaultMix = (m: MixSettings) => JSON.stringify({ ...m, enabled: true }) === JSON.stringify(defaultMix());

/** A preset applied to a song keeps that song's own on/off for separated playback. */
export const applyPreset = (current: MixSettings, preset: MixSettings): MixSettings => ({ ...cleanMix(preset), enabled: current.enabled });

export function update(m: MixSettings, stem: StemName, p: Partial<StemSetting>): MixSettings {
  return { ...m, stems: { ...m.stems, [stem]: { ...m.stems[stem], ...p } } };
}

/** Mute all: every stem muted; pressing again un-mutes them all. */
export function toggleMuteAll(m: MixSettings): MixSettings {
  const all = STEMS.every((s) => m.stems[s].mute);
  const stems = { ...m.stems };
  for (const s of STEMS) stems[s] = { ...stems[s], mute: !all };
  return { ...m, stems };
}

// ---------------------------------------------------------------- chunk timing

/** The chunk that plays at [t] seconds. */
export const chunkAt = (t: number, man: Pick<Manifest, "chunkSeconds" | "chunks">) =>
  Math.max(0, Math.min(man.chunks - 1, Math.floor(t / man.chunkSeconds)));
/** Where chunk [k]'s file starts in the song (each file has padSeconds of the previous chunk first). */
export const fileStart = (k: number, man: Pick<Manifest, "chunkSeconds" | "padSeconds">) => Math.max(0, k * man.chunkSeconds - man.padSeconds);
/** The part of the song chunk [k] is played for: [start, end). */
export const chunkSpan = (k: number, man: Pick<Manifest, "chunkSeconds" | "duration">) =>
  [k * man.chunkSeconds, Math.min(man.duration, (k + 1) * man.chunkSeconds)] as const;

/** "about 12 min" from the worker's measured speed. */
export function splitEstimate(durationS: number | undefined, secondsPerMinute: number | undefined): string | null {
  if (!durationS || !secondsPerMinute) return null;
  const min = Math.max(1, Math.round((durationS / 60) * secondsPerMinute / 60));
  return `about ${min} min`;
}
