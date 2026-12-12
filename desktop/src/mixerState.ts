// The instrument mixer's state for the song playing on this computer: whether it has stems (or a split is
// on its way), your saved mix for it, and your presets. Changes apply to the sound at once and are saved
// to the server shortly after (so they come back when you play the song again, on this or another PC).
import { notices } from "./connect";
import * as P from "./player";
import {
  applyPreset, cleanMix, defaultMix, isDefaultMix, stemsApi, toggleMuteAll, update,
  type MixSettings, type Preset, type SongStems, type StemName, type StemSetting, type StemsStatus,
} from "./stemsApi";
import { Store } from "./store";

export interface MixerView {
  songId: string | null;
  info: SongStems | null;        // the song's stems (or the split job's state)
  status: StemsStatus | null;    // the server's: switched on? worker running? how fast?
  mix: MixSettings;
  saved: boolean;                // a mix is saved for this song
  loading: boolean;
  error: string | null;
  presets: Preset[];
}

export const mixer = new Store<MixerView>({ songId: null, info: null, status: null, mix: defaultMix(), saved: false, loading: false, error: null, presets: [] });
const set = (p: Partial<MixerView>) => mixer.update((m) => ({ ...m, ...p }));

let poll: ReturnType<typeof setTimeout> | null = null;
let saveTimer: ReturnType<typeof setTimeout> | null = null;
let loadedFor: string | null = null;
let wantStart = false;           // you asked for this split: switch to the stems when it's done

const errText = (e: unknown) => (e instanceof Error ? e.message : String(e));

function failed(e: unknown) {
  notices.set(`Separated playback stopped (${errText(e)}). Playing the original.`);
}

/** Starts the stems if this song has them and its mix says "separated playback on". */
async function maybeStart() {
  const m = mixer.get();
  if (!m.songId || m.info?.state !== "completed" || !m.info.manifest || !m.mix.enabled) return;
  if (P.stemsOn.get() === m.songId) return;
  await P.startStems(m.songId, { ...m.info.manifest, hash: m.info.hash ?? m.info.manifest.hash }, m.mix, failed);
}

async function load(songId: string | null) {
  if (poll) clearTimeout(poll);
  poll = null;
  loadedFor = songId;
  wantStart = false;
  if (!songId) { set({ songId: null, info: null, mix: defaultMix(), saved: false, error: null }); return; }
  set({ songId, info: null, mix: defaultMix(), saved: false, loading: true, error: null });
  try {
    const [info, mix] = await Promise.all([stemsApi.song(songId), stemsApi.mix(songId).catch(() => ({ saved: false, settings: defaultMix() }))]);
    if (loadedFor !== songId) return;
    set({ info, mix: cleanMix(mix.settings), saved: mix.saved, loading: false });
    // only a mix you saved turns the stems on by itself; otherwise you choose it in the mixer
    if (mix.saved) await maybeStart();
    watch();
  } catch (e) {
    if (loadedFor === songId) set({ loading: false, error: errText(e) });
  }
}

/** While a split is waiting or running, ask how it's going every few seconds. */
function watch() {
  const m = mixer.get();
  if (!m.songId || !(m.info?.state === "queued" || m.info?.state === "processing")) return;
  const songId = m.songId;
  poll = setTimeout(async () => {
    if (loadedFor !== songId) return;
    try {
      const info = await stemsApi.song(songId);
      if (loadedFor !== songId) return;
      set({ info });
      if (info.state === "completed") {
        if (wantStart) { notices.set("Stems ready. You're hearing the mixer now."); await maybeStart(); }
        else notices.set("Stems ready for this song.");
      } else if (info.state === "failed") notices.set(`Couldn't split this song: ${info.message ?? "unknown error"}`);
    } catch { /* try again next time */ }
    watch();
  }, 3000);
}

let lastSong: string | null | undefined;
P.local.subscribe(() => {
  const id = P.current()?.id ?? null;
  if (id !== lastSong) { lastSong = id; load(id); }
});

export const mixerActions = {
  async refreshStatus() {
    try { set({ status: await stemsApi.status() }); } catch { /* older server: no mixer */ }
  },
  /** Asks again whether this song can be split (the switch or the server's memory may have changed). */
  async refreshSong() {
    const songId = mixer.get().songId;
    if (!songId || mixer.get().loading) return;
    try {
      const info = await stemsApi.song(songId);
      if (mixer.get().songId !== songId) return;
      set({ info });
      if (!poll) watch();
    } catch { /* keep what we had */ }
  },
  async loadPresets() {
    try { set({ presets: (await stemsApi.presets()).presets }); } catch { /* none */ }
  },
  async split() {
    const m = mixer.get();
    const song = P.current();
    if (!m.songId || !song) return;
    try {
      wantStart = true;
      const info = await stemsApi.split(m.songId, song.title, song.artist);
      set({ info, mix: { ...m.mix, enabled: true } });
      if (info.state === "completed") await maybeStart();
      else watch();
    } catch (e) { notices.set(errText(e)); }
  },
  async cancel() {
    const m = mixer.get();
    if (!m.songId) return;
    try { set({ info: { ...(await stemsApi.cancel(m.songId)), available: m.info?.available ?? false } }); } catch (e) { notices.set(errText(e)); }
  },
  /** Any change: heard at once, saved a moment later. */
  setMix(mix: MixSettings) {
    const m = mixer.get();
    set({ mix, saved: true });
    P.setStemMix(mix);
    if (!m.songId) return;
    const songId = m.songId;
    if (saveTimer) clearTimeout(saveTimer);
    saveTimer = setTimeout(() => { stemsApi.saveMix(songId, mix).catch(() => notices.set("Couldn't save your mix")); }, 700);
  },
  stem(stem: StemName, p: Partial<StemSetting>) { mixerActions.setMix(update(mixer.get().mix, stem, p)); },
  master(v: number) { mixerActions.setMix({ ...mixer.get().mix, master: v }); },
  muteAll() { mixerActions.setMix(toggleMuteAll(mixer.get().mix)); },
  /** Every stem back to 100 %, no EQ, nothing muted or soloed (separated playback stays on). */
  reset() { mixerActions.setMix({ ...defaultMix(), enabled: mixer.get().mix.enabled }); },
  /** Separated playback on or off for this song (your stem settings are kept). */
  async enable(on: boolean) {
    const mix = { ...mixer.get().mix, enabled: on };
    mixerActions.setMix(mix);
    if (on) await maybeStart();
    else P.dropStems(true);
  },
  /** The song exactly as released: separated playback off and this song's mix forgotten. */
  async restoreOriginal() {
    const m = mixer.get();
    P.dropStems(true);
    if (saveTimer) clearTimeout(saveTimer);
    set({ mix: { ...defaultMix(), enabled: false }, saved: false });
    if (m.songId) await stemsApi.forgetMix(m.songId).catch(() => {});
  },
  async savePreset(name: string) {
    try { set({ presets: (await stemsApi.savePreset(name, mixer.get().mix)).presets }); notices.set(`Preset "${name}" saved`); }
    catch (e) { notices.set(errText(e)); }
  },
  applyPreset(p: Preset) { mixerActions.setMix(applyPreset(mixer.get().mix, p.settings)); },
  async deletePreset(name: string) {
    try { set({ presets: (await stemsApi.deletePreset(name)).presets }); } catch (e) { notices.set(errText(e)); }
  },
  isDefault: () => isDefaultMix(mixer.get().mix),
};
