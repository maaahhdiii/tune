// This computer's player: <audio> streaming from Navidrome, with a queue like the phone's, and Spotify's
// playback extras: crossfade (two songs overlap), volume normalisation (each song's loudness, measured by
// the server), Autoplay (similar songs when the list ends) and Smart Shuffle (suggestions mixed in).
import { artOf, scrobble, streamUrl, sync, type Song } from "./api";
import { hidden } from "./hidden";
import { trackListen } from "./listens";
import { offlineUrl } from "./offline";
import { radioFor, server, toSong } from "./server";
import { EQ_BANDS, eq, playback, quality } from "./settings";
import { StemEngine } from "./stemEngine";
import { stemsApi, type Manifest, type MixSettings, type StemName } from "./stemsApi";
import { Store } from "./store";

export type Repeat = "off" | "all" | "one";

export interface LocalState {
  queue: Song[];          // in play order (shuffle reorders it, keeping `original` to undo)
  index: number;
  isPlaying: boolean;
  isBuffering: boolean;
  positionMs: number;
  durationMs: number;
  shuffle: boolean;
  /** Smart Shuffle: shuffle plus suggested songs (Spotify's third shuffle state) */
  smart: boolean;
  repeat: Repeat;
  volume: number;         // 0..1
  contextName?: string;
  contextId?: string;
}

const VOLUME_KEY = "tune.volume";
const PLAYED_KEY = "tune.played";

/** Spotify's private session: nothing you play is scrobbled or kept in Recently played. */
export const privateSession = new Store(localStorage.getItem("tune.private") === "1");
privateSession.subscribe(() => localStorage.setItem("tune.private", privateSession.get() ? "1" : "0"));

/** Recently played on this computer, newest first. */
export interface Played { song: Song; at: number; contextName?: string; contextId?: string }
export const played = new Store<Played[]>((() => { try { return JSON.parse(localStorage.getItem(PLAYED_KEY) || "[]"); } catch { return []; } })());
function remember(song: Song, s: LocalState) {
  if (privateSession.get()) return;
  const list = [{ song, at: Date.now(), contextName: s.contextName, contextId: s.contextId }, ...played.get().filter((p) => p.song.id !== song.id)].slice(0, 50);
  played.set(list);
  try { localStorage.setItem(PLAYED_KEY, JSON.stringify(list)); } catch {}
}
const scrobbleIfPublic = (id: string, submission: boolean) => { if (!privateSession.get()) scrobble(id, submission); };

let original: Song[] | null = null;    // the queue before shuffling
let scrobbled: string | null = null;

export const local = new Store<LocalState>({
  queue: [], index: -1, isPlaying: false, isBuffering: false, positionMs: 0, durationMs: 0,
  shuffle: false, smart: false, repeat: "off", volume: Number(localStorage.getItem(VOLUME_KEY) ?? 0.7), contextName: undefined,
});

/** Bumped when something other than the progress changes (Connect reports those right away). */
export const changes = new Store(0);
const changed = () => changes.update((n) => n + 1);

export const current = (s = local.get()) => s.queue[s.index];
export const upNext = (s = local.get()) => s.queue.slice(s.index + 1);

function patch(p: Partial<LocalState>, notify = true) {
  local.update((s) => ({ ...s, ...p }));
  if (notify) changed();
}

// ---------------------------------------------------------------- the audio elements

// The equalizer's Web Audio graph (built when it's first switched on, see below).
let graph: { ctx: AudioContext; input: AudioNode; filters: BiquadFilterNode[] } | null = null;
// One AudioContext for the equalizer and the instrument mixer (the mixer's output goes through the EQ).
let sharedCtx: AudioContext | null = null;
const audioCtx = () => (sharedCtx ??= new AudioContext());
// The instrument mixer: when set, the current song plays from its stems and `audio` stays paused.
let stems: { engine: StemEngine; songId: string; master: number; timer: ReturnType<typeof setInterval> } | null = null;
const joined = new WeakSet<HTMLAudioElement>();

// `audio` plays the current song. During a crossfade, `tail` is the song before it, fading out.
let audio = makeAudio();
let tail: { el: HTMLAudioElement; song: Song | undefined } | null = null;
let fadeIn = 1, fadeOut = 1;
let fadeTimer: ReturnType<typeof setInterval> | null = null;
let crossedAt: string | null = null;    // the song (and place) a crossfade already started from

function makeAudio(): HTMLAudioElement {
  const el = new Audio();
  el.preload = "auto";
  if (graph) { el.crossOrigin = "anonymous"; connect(el); }
  el.addEventListener("playing", () => { if (el === audio && !stems) patch({ isPlaying: true, isBuffering: false }); });
  el.addEventListener("play", () => { if (graph && graph.ctx.state === "suspended") graph.ctx.resume().catch(() => {}); });
  el.addEventListener("pause", () => { if (el === audio && !stems) patch({ isPlaying: false, positionMs: el.currentTime * 1000 }); });
  el.addEventListener("waiting", () => { if (el === audio && !stems) patch({ isBuffering: true }, false); });
  el.addEventListener("ended", () => { if (el === audio && !stems) next(true); });
  el.addEventListener("error", () => {
    if (el !== audio || !el.src || stems) return;
    patch({ isPlaying: false, isBuffering: false });
    if (current()) setTimeout(() => next(true), 1500);    // an unplayable file: go on, like the phone
  });
  el.addEventListener("durationchange", () => { if (el === audio && isFinite(el.duration)) patch({ durationMs: el.duration * 1000 }, false); });
  el.addEventListener("timeupdate", () => { if (el === audio && !stems) onTime(); });
  return el;
}

function onTime(ms = audio.currentTime * 1000, paused = audio.paused) {
  patch({ positionMs: ms }, false);
  const song = current();
  const s = local.get();
  trackListen(song, !paused, privateSession.get());     // Your stats and Made for you
  const dur = s.durationMs;
  if (song && scrobbled !== song.id && dur > 0 && (ms >= dur / 2 || ms >= 240_000)) {
    scrobbled = song.id;
    scrobbleIfPublic(song.id, true);
  }
  // crossfade: start the next song while this one fades out
  const cf = playback.get().crossfade;
  const key = `${s.index}:${song?.id}`;
  if (cf > 0 && song && !stems && !tail && crossedAt !== key && dur > 0 && !audio.paused && s.repeat !== "one" && !sleep.get()?.endOfSong) {
    const left = dur - ms;
    const to = nextIndex(s);
    if (left <= cf * 1000 && left > 400 && to !== null) { crossedAt = key; startCrossfade(to, Math.min(cf, left / 1000)); }
  }
}

function startCrossfade(to: number, seconds: number) {
  tail = { el: audio, song: current() };
  audio = makeAudio();
  fadeIn = 0; fadeOut = 1;
  loadIndex(to, 0, true, true);
  const t0 = performance.now();
  if (fadeTimer) clearInterval(fadeTimer);
  fadeTimer = setInterval(() => {
    const x = Math.min(1, (performance.now() - t0) / (seconds * 1000));
    fadeIn = Math.sin((x * Math.PI) / 2);       // equal power: no dip in the middle
    fadeOut = Math.cos((x * Math.PI) / 2);
    applyVolume();
    if (x >= 1) endCrossfade();
  }, 50);
}

/** Ends a crossfade now (it finished, or you paused, skipped or seeked). */
function endCrossfade() {
  if (fadeTimer) clearInterval(fadeTimer);
  fadeTimer = null;
  if (tail) {
    const el = tail.el;
    tail = null;
    el.pause();
    el.removeAttribute("src");
    el.load();
  }
  fadeIn = 1; fadeOut = 1;
  applyVolume();
}

// ---------------------------------------------------------------- volume and normalisation

const gains = new Map<string, number>();      // dB per song, from the server
const clamp01 = (v: number) => Math.max(0, Math.min(1, v));
function level(song: Song | undefined) {
  if (!song || !playback.get().normalize) return 1;
  const g = gains.get(song.id);
  return g == null ? 1 : Math.pow(10, g / 20);
}
function applyVolume() {
  const v = local.get().volume;
  if (stems) stems.engine.setMaster(v * level(current()) * stems.master);
  audio.volume = clamp01(v * level(current()) * fadeIn);
  if (tail) tail.el.volume = clamp01(v * level(tail.song) * fadeOut);
}

/** Asks the server how loud the next songs are (songs it hasn't measured yet are measured first). */
async function fetchGains() {
  if (!playback.get().normalize) return;
  const s = local.get();
  const ids = s.queue.slice(Math.max(0, s.index), s.index + 25).map((x) => x.id).filter((id) => !gains.has(id));
  if (!ids.length) return;
  try {
    const r = await sync<{ gains: Record<string, number> }>(`library/loudness?ids=${ids.map(encodeURIComponent).join(",")}`);
    for (const [k, v] of Object.entries(r.gains)) gains.set(k, v);
    if (audio.currentTime < 10) applyVolume();       // not mid-song: a sudden jump would be worse
  } catch { /* older server, or offline: play as is */ }
}
playback.subscribe(() => { applyVolume(); fetchGains(); });

// ---------------------------------------------------------------- loading a song

function nextIndex(s: LocalState): number | null {
  if (s.index + 1 < s.queue.length) return s.index + 1;
  if (s.repeat === "all" && s.queue.length) return 0;
  return null;
}

function loadIndex(i: number, startMs = 0, play = true, crossfading = false) {
  if (!crossfading) endCrossfade();
  dropStems();                                  // a new song starts as the original (the mixer may switch it)
  const s = local.get();
  const song = s.queue[i];
  if (!song) return;
  scrobbled = null;
  if (eq.get().on) ensureEq();
  audio.src = offlineUrl(song.id) ?? streamUrl(song.id, quality.get().kbps);     // downloaded songs play from this computer
  if (startMs > 0) {
    const el = audio;
    const seek = () => { el.currentTime = startMs / 1000; el.removeEventListener("loadedmetadata", seek); };
    el.addEventListener("loadedmetadata", seek);
  }
  patch({ index: i, positionMs: startMs, durationMs: (song.duration ?? 0) * 1000, isBuffering: play });
  applyVolume();
  if (play) audio.play().catch(() => patch({ isPlaying: false, isBuffering: false }));
  else patch({ isPlaying: false, isBuffering: false });
  scrobbleIfPublic(song.id, false);
  remember(song, local.get());
  updateMediaSession();
  fetchGains();
  if (i >= s.queue.length - 2 && s.repeat === "off") autoplayTopUp();
}

function shuffled<T>(a: T[]): T[] {
  const b = [...a];
  for (let i = b.length - 1; i > 0; i--) { const j = Math.floor(Math.random() * (i + 1)); [b[i], b[j]] = [b[j], b[i]]; }
  return b;
}

// ---------------------------------------------------------------- Autoplay and Smart Shuffle

let toppedUpFrom: string | null = null;
/** Spotify's Autoplay: near the end of the list, similar songs are added so the music doesn't stop. */
async function autoplayTopUp() {
  const seed = local.get().queue.at(-1);
  if (!playback.get().autoplay || !seed || toppedUpFrom === seed.id) return;
  toppedUpFrom = seed.id;
  const have = new Set(local.get().queue.map((x) => x.id));
  const more = (await radioFor(seed).catch(() => [] as Song[])).filter((x) => !have.has(x.id) && !hidden.get().has(x.id)).slice(0, 25);
  if (!more.length || !playback.get().autoplay) return;
  const s = local.get();
  if (s.queue.at(-1)?.id !== seed.id) return;            // the queue changed meanwhile
  patch({ queue: [...s.queue, ...more.map((x): Song => ({ ...x, suggested: "autoplay" }))] });
}

/** Smart Shuffle: a suggested song (similar to what's in the list) after every 3 of yours. */
async function addSuggestions() {
  const s = local.get();
  const mine = s.queue.filter((x) => !x.suggested);
  const seeds = shuffled(mine).slice(0, 5);
  const have = new Set([...s.queue.map((x) => x.id), ...hidden.get()]);
  const found: Song[] = [];
  for (const list of await Promise.all(seeds.map((x) => server.similar(x.id, 12).catch(() => [])))) {
    for (const x of list) if (!have.has(x.id)) { have.add(x.id); found.push({ ...toSong(x), suggested: "smart" }); }
  }
  const picks = shuffled(found);
  if (!picks.length || !local.get().smart) return;
  const now = local.get();
  const rest = now.queue.slice(now.index + 1);
  const mixed: Song[] = [];
  rest.forEach((x, i) => { mixed.push(x); if (i % 3 === 2 && picks.length) mixed.push(picks.shift()!); });
  patch({ queue: [...now.queue.slice(0, now.index + 1), ...mixed] });
}

function dropSuggestions(kind: "smart") {
  const s = local.get();
  const cur = current();
  const q = s.queue.filter((x, i) => i === s.index || x.suggested !== kind);
  patch({ queue: q, index: cur ? q.indexOf(cur) : s.index });
}

// ---------------------------------------------------------------- commands

export function play(songs: Song[], index = 0, opts: { shuffle?: boolean; contextName?: string; contextId?: string; positionMs?: number; autoplay?: boolean } = {}) {
  if (!songs.length) return;
  let queue = [...songs];
  let start = Math.max(0, Math.min(index, songs.length - 1));
  original = null;
  toppedUpFrom = null;
  const shuffle = opts.shuffle ?? local.get().shuffle;
  if (shuffle) {
    original = [...songs];
    const first = songs[start];
    queue = [first, ...shuffled(songs.filter((_, i) => i !== start))];
    start = 0;
  }
  const smart = shuffle && local.get().smart;
  patch({ queue, index: start, shuffle, smart, contextName: opts.contextName, contextId: opts.contextId }, false);
  loadIndex(start, opts.positionMs ?? 0, opts.autoplay ?? true);
  if (smart) addSuggestions();
}

export function togglePlay() { local.get().isPlaying ? pause() : resume(); }
export function pause() {
  endCrossfade();
  if (stems) { stems.engine.pause(); patch({ isPlaying: false, isBuffering: false, positionMs: stems.engine.currentTime() * 1000 }); return; }
  audio.pause();
}
export function resume() {
  if (!current()) return;
  if (stems) { stems.engine.start(stems.engine.currentTime()); patch({ isPlaying: true }); return; }
  if (!audio.src) { loadIndex(local.get().index, local.get().positionMs); return; }
  audio.play().catch(() => {});
}
/** Where the current song is (s), whichever way it plays. */
const position = () => stems ? stems.engine.currentTime() : audio.currentTime;

export function next(auto = false) {
  const s = local.get();
  if (auto && sleep.get()?.endOfSong) { stopForSleep(); return; }     // sleep timer: "End of song"
  if (auto && s.repeat === "one") {
    if (stems) { stems.engine.start(0); patch({ isPlaying: true, positionMs: 0 }); return; }
    audio.currentTime = 0; audio.play().catch(() => {}); return;
  }
  const to = nextIndex(s);
  if (to !== null) loadIndex(to);
  else if (auto) {
    if (stems) { stems.engine.pause(); stems.engine.seek(0); }
    audio.pause(); audio.currentTime = 0; patch({ isPlaying: false, positionMs: 0 });
  }
}

export function previous() {
  const s = local.get();
  if (position() > 3 || s.index === 0) { seek(0); return; }
  loadIndex(s.index - 1);
}

export function seek(ms: number) {
  if (!current()) return;
  endCrossfade();
  crossedAt = null;
  if (stems) stems.engine.seek(Math.max(0, ms / 1000));
  else audio.currentTime = Math.max(0, ms / 1000);
  patch({ positionMs: ms });
}

export function setVolume(v: number) {
  const vol = clamp01(v);
  localStorage.setItem(VOLUME_KEY, String(vol));
  patch({ volume: vol });
  applyVolume();
}

export function setShuffle(on: boolean, smart = false) {
  const s = local.get();
  if (on && smart && !s.smart) {
    if (!s.shuffle) setShuffle(true);
    patch({ smart: true });
    addSuggestions();
    return;
  }
  if (s.smart && (!on || !smart)) { patch({ smart: false }); dropSuggestions("smart"); }
  if (on === local.get().shuffle) return;
  const now = local.get();
  const cur = current();
  if (on) {
    original = [...now.queue];
    const rest = now.queue.filter((_, i) => i !== now.index);
    patch({ shuffle: true, queue: cur ? [cur, ...shuffled(rest)] : shuffled(rest), index: cur ? 0 : -1 });
  } else {
    const q = (original ?? now.queue).filter((x) => x.suggested !== "smart");
    original = null;
    const i = cur ? q.findIndex((x) => x.id === cur.id) : -1;
    patch({ shuffle: false, queue: q, index: i >= 0 ? i : now.index });
  }
}

/** Spotify's shuffle button: off → shuffle → Smart Shuffle → off. */
export function cycleShuffle() {
  const s = local.get();
  if (!s.shuffle) setShuffle(true);
  else if (!s.smart) setShuffle(true, true);
  else setShuffle(false);
}

export function setRepeat(r: Repeat) {
  patch({ repeat: r });
  if (r === "off" && local.get().index >= local.get().queue.length - 2) autoplayTopUp();
}
export function cycleRepeat() {
  const r = local.get().repeat;
  setRepeat(r === "off" ? "all" : r === "all" ? "one" : "off");
}

/** [i] counts from the song after the current one. */
export function skipTo(i: number) {
  const s = local.get();
  if (s.index + 1 + i < s.queue.length) loadIndex(s.index + 1 + i);
}

export function removeAt(i: number) {
  const s = local.get();
  const at = s.index + 1 + i;
  if (at >= s.queue.length) return;
  const q = [...s.queue];
  q.splice(at, 1);
  patch({ queue: q });
}

export function clearUpNext() {
  const s = local.get();
  toppedUpFrom = current()?.id ?? null;      // "Clear queue" also means no Autoplay for this song
  patch({ queue: s.queue.slice(0, s.index + 1) });
}

/** Moves an up-next song ([from] and [to] count from the song after the current one). */
export function moveInQueue(from: number, to: number) {
  const s = local.get();
  const a = s.index + 1 + from, b = s.index + 1 + to;
  if (from === to || a >= s.queue.length || b >= s.queue.length || a < 0 || b < 0) return;
  const q = [...s.queue];
  const [song] = q.splice(a, 1);
  q.splice(b, 0, song);
  patch({ queue: q });
}

export function playNext(songs: Song[]) {
  const s = local.get();
  if (!current()) { play(songs); return; }
  const q = [...s.queue];
  q.splice(s.index + 1, 0, ...songs);
  patch({ queue: q });
}

export function addToQueue(songs: Song[]) {
  if (!current()) { play(songs); return; }
  // like Spotify: your songs go before Autoplay's
  const q = local.get().queue;
  const auto = q.findIndex((x, i) => i > local.get().index && x.suggested === "autoplay");
  patch({ queue: auto < 0 ? [...q, ...songs] : [...q.slice(0, auto), ...songs, ...q.slice(auto)] });
}

// ---------------------------------------------------------------- sleep timer

/** Stops playback at a time, or when the song playing now ends (like Spotify's sleep timer). */
export const sleep = new Store<{ endsAt?: number; endOfSong?: boolean } | null>(null);
let sleepTimer: ReturnType<typeof setTimeout> | null = null;
export function setSleep(minutes: number | "end" | null) {
  if (sleepTimer) clearTimeout(sleepTimer);
  sleepTimer = null;
  if (minutes === null) { sleep.set(null); return; }
  if (minutes === "end") { sleep.set({ endOfSong: true }); return; }
  const endsAt = Date.now() + minutes * 60_000;
  sleep.set({ endsAt });
  sleepTimer = setTimeout(stopForSleep, minutes * 60_000);
}
function stopForSleep() {
  if (sleepTimer) clearTimeout(sleepTimer);
  sleepTimer = null;
  sleep.set(null);
  pause();
}

// ---------------------------------------------------------------- equalizer (Web Audio)

// The graph is built the first time the equalizer is switched on (it can't be undone for an <audio>
// element); every element made after that joins it. The main process lets this app read your server's
// audio (it sends no CORS headers itself).
function connect(el: HTMLAudioElement) {
  if (!graph || joined.has(el)) return;
  if (el.crossOrigin !== "anonymous") {
    const wasPlaying = !el.paused, at = el.currentTime, src = el.src;
    el.crossOrigin = "anonymous";
    if (src) { el.src = src; el.currentTime = at; if (wasPlaying) el.play().catch(() => {}); }
  }
  graph.ctx.createMediaElementSource(el).connect(graph.input);
  joined.add(el);
}
function ensureEq() {
  if (graph) return;
  try {
    const ctx = audioCtx();
    const filters = EQ_BANDS.map((hz, i) => {
      const f = ctx.createBiquadFilter();
      f.type = i === 0 ? "lowshelf" : i === EQ_BANDS.length - 1 ? "highshelf" : "peaking";
      f.frequency.value = hz;
      f.Q.value = 1;
      return f;
    });
    filters.reduce<AudioNode | null>((prev, f) => { prev?.connect(f); return f; }, null)!.connect(ctx.destination);
    graph = { ctx, input: filters[0], filters };
    if (stems) { stems.engine.output.disconnect(); stems.engine.output.connect(graph.input); }
    connect(audio);
    if (tail) connect(tail.el);
    applyEq();
  } catch { graph = null; }
}
function applyEq() {
  if (!graph) return;
  const e = eq.get();
  graph.filters.forEach((f, i) => { f.gain.value = e.on ? (e.gains[i] ?? 0) : 0; });
}
eq.subscribe(() => { if (eq.get().on) ensureEq(); applyEq(); });

/** A new streaming quality applies from the next song; restart this one at the same spot to hear it now. */
quality.subscribe(() => {
  const s = local.get();
  if (current() && audio.src && !stems) loadIndex(s.index, audio.currentTime * 1000, s.isPlaying);
});

// ---------------------------------------------------------------- instrument mixer (stems)

/** Is the current song playing from its stems? */
export const stemsOn = new Store<string | null>(null);

/** Switches the current song to its stems, at the place it's at (the original keeps playing until the
 *  first chunk is decoded, so there's no silence while it loads). */
export async function startStems(songId: string, man: Manifest, mix: MixSettings, onError: (e: unknown) => void): Promise<boolean> {
  if (current()?.id !== songId || stems?.songId === songId) return !!stems;
  const ctx = audioCtx();
  let engine: StemEngine;
  engine = new StemEngine(ctx, man, (s, k) => stemsApi.chunk(man.hash, s, k), {
    onEnded: () => { if (stems?.engine === engine) next(true); },
    onBuffering: (b) => { if (stems?.engine === engine) patch({ isBuffering: b }, false); },
    onError: (e) => { if (stems?.engine === engine) { dropStems(true); onError(e); } },
  });
  engine.output.connect(graph ? graph.input : ctx.destination);
  engine.setMix(mix);
  try { await engine.prepare(position()); } catch (e) { engine.destroy(); onError(e); return false; }
  if (current()?.id !== songId) { engine.destroy(); return false; }
  endCrossfade();
  const playing = !audio.paused;
  const at = audio.currentTime;
  stems = { engine, songId, master: mix.master, timer: setInterval(() => {
    if (stems?.engine !== engine) return;
    onTime(engine.currentTime() * 1000, !engine.isPlaying);
  }, 250) };
  applyVolume();
  if (playing) { await engine.start(at); audio.pause(); }
  else engine.seek(at);
  stemsOn.set(songId);
  return true;
}

/** Back to the original file, at the same place (resume = keep playing if the stems were playing). */
export function dropStems(resume = false) {
  if (!stems) return;
  const { engine, timer } = stems;
  const at = engine.currentTime(), playing = engine.isPlaying;
  stems = null;
  clearInterval(timer);
  engine.destroy();
  stemsOn.set(null);
  if (resume) {
    audio.currentTime = at;
    if (playing) audio.play().catch(() => {});
  }
  applyVolume();
}

export function setStemMix(mix: MixSettings) {
  if (!stems) return;
  stems.engine.setMix(mix);
  stems.master = mix.master;
  applyVolume();
}

export const stemMeters = (): Record<StemName, number> | null => stems ? stems.engine.meters() : null;

// Windows' media keys and the volume flyout show and control Tune
function updateMediaSession() {
  const song = current();
  if (!("mediaSession" in navigator) || !song) return;
  const art = artOf(song, 512);
  navigator.mediaSession.metadata = new MediaMetadata({
    title: song.title, artist: song.artist ?? "", album: song.album ?? "",
    artwork: art ? [{ src: art, sizes: "512x512" }] : [],
  });
}
if ("mediaSession" in navigator) {
  const ms = navigator.mediaSession;
  ms.setActionHandler("play", () => resume());
  ms.setActionHandler("pause", () => pause());
  ms.setActionHandler("nexttrack", () => next());
  ms.setActionHandler("previoustrack", () => previous());
  ms.setActionHandler("seekto", (d) => d.seekTime != null && seek(d.seekTime * 1000));
}
applyVolume();
