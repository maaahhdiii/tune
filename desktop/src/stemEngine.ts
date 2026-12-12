// Plays one song from its stems with Web Audio, in sync:
//
//   chunk source ─ fade ─┐
//   chunk source ─ fade ─┴─ stem gain ─ low shelf ─ mid peak ─ high shelf ─ meter ─┐
//   ... (six stems) .................................................................├─ master ─ output
//
// The stems arrive as 20 s chunks (each with 1 s of its neighbours, see stems-worker/separate.py). Every
// stem's chunk is started at the same AudioContext time, so the six stay sample-locked; consecutive chunks
// overlap by 20 ms with a cross-fade, so the joins can't click. Only the chunk playing and the next one or
// two are kept decoded (a whole song of six decoded stems would be ~500 MB).
import { chunkAt, chunkSpan, fileStart, STEMS, stemGains, stemsIn, type Manifest, type MixSettings, type StemName } from "./stemsApi";

const XF = 0.02;            // cross-fade at chunk joins (s)
const LEAD = 0.05;          // start this far ahead of "now", so every stem starts at the same instant
const AHEAD = 6;            // schedule the next chunk this many seconds before it's needed
const RAMP = 0.03;          // time constant of volume/EQ changes (s): smooth, no zipper noise

export interface EngineEvents {
  onEnded(): void;
  onBuffering(buffering: boolean): void;
  onError(e: unknown): void;
}

interface Strip { gain: GainNode; low: BiquadFilterNode; mid: BiquadFilterNode; high: BiquadFilterNode; meter: AnalyserNode }
interface Playing { k: number; end: number; sources: AudioBufferSourceNode[] }
type Chunk = Record<StemName, AudioBuffer>;

export class StemEngine {
  readonly output: GainNode;
  private strips = {} as Record<StemName, Strip>;
  private ready = new Map<number, Chunk>();
  private loading = new Map<number, Promise<Chunk>>();
  private playing: Playing[] = [];
  private isOn = false;
  private pos = 0;               // song time while paused
  private startCtx = 0;          // ctx time at which song time startPos plays
  private startPos = 0;
  private gen = 0;               // bumped by every start/pause: a stale async start gives up
  private timer: ReturnType<typeof setInterval> | null = null;
  private dead = false;
  private meterBuf = new Float32Array(1024);
  private names: StemName[];     // the stems this split has

  constructor(private ctx: AudioContext, readonly manifest: Manifest,
              private fetchChunk: (stem: StemName, k: number) => Promise<ArrayBuffer>, private ev: EngineEvents) {
    this.output = ctx.createGain();
    this.names = stemsIn(manifest);
    for (const s of STEMS) {
      const gain = ctx.createGain();
      const low = ctx.createBiquadFilter(); low.type = "lowshelf"; low.frequency.value = 200;
      const mid = ctx.createBiquadFilter(); mid.type = "peaking"; mid.frequency.value = 1000; mid.Q.value = 0.9;
      const high = ctx.createBiquadFilter(); high.type = "highshelf"; high.frequency.value = 4000;
      const meter = ctx.createAnalyser(); meter.fftSize = 1024; meter.smoothingTimeConstant = 0;
      gain.connect(low).connect(mid).connect(high).connect(meter).connect(this.output);
      this.strips[s] = { gain, low, mid, high, meter };
    }
  }

  get duration() { return this.manifest.duration; }
  get isPlaying() { return this.isOn; }

  /** Song time now (s). */
  currentTime(): number {
    if (!this.isOn) return this.pos;
    return Math.min(this.duration, this.startPos + Math.max(0, this.ctx.currentTime - this.startCtx));
  }

  /** Decodes the chunk at [at] without playing (so a later start() is immediate). */
  prepare(at: number): Promise<unknown> { return this.load(chunkAt(at, this.manifest)); }

  /** Plays from [at] seconds (waits, "buffering", if that chunk isn't here yet). */
  async start(at: number): Promise<void> {
    if (this.dead) return;
    const g = ++this.gen;
    this.stopSources();
    this.pos = Math.max(0, Math.min(at, this.duration));
    this.isOn = true;
    const k = chunkAt(this.pos, this.manifest);
    let bufs = this.ready.get(k);
    if (!bufs) {
      this.ev.onBuffering(true);
      try { bufs = await this.load(k); } catch (e) { if (g === this.gen) { this.isOn = false; this.ev.onError(e); } return; }
      if (g !== this.gen || this.dead) return;
      this.ev.onBuffering(false);
    }
    if (this.ctx.state === "suspended") await this.ctx.resume().catch(() => {});
    if (g !== this.gen || this.dead) return;
    this.startCtx = this.ctx.currentTime + LEAD;
    this.startPos = this.pos;
    this.schedule(k, bufs, this.pos, false);
    this.load(k + 1).catch(() => {});
    if (this.timer) clearInterval(this.timer);
    this.timer = setInterval(() => this.tick(), 200);
  }

  pause() {
    this.pos = this.currentTime();
    this.isOn = false;
    this.gen++;
    this.stopSources();
    if (this.timer) clearInterval(this.timer);
    this.timer = null;
  }

  seek(at: number) {
    if (this.isOn) this.start(at);
    else this.pos = Math.max(0, Math.min(at, this.duration));
  }

  /** Volume (0–150 %), mute, solo and EQ of every stem, changed smoothly while playing. */
  setMix(m: MixSettings) {
    const g = stemGains(m);
    const now = this.ctx.currentTime;
    for (const s of STEMS) {
      const st = this.strips[s], e = m.stems[s].eq;
      st.gain.gain.setTargetAtTime(g[s], now, RAMP);
      st.low.gain.setTargetAtTime(e.low, now, RAMP);
      st.mid.gain.setTargetAtTime(e.mid, now, RAMP);
      st.high.gain.setTargetAtTime(e.high, now, RAMP);
    }
  }

  /** The whole mix's level (your volume × normalisation × the mixer's master). */
  setMaster(v: number) { this.output.gain.setTargetAtTime(Math.max(0, v), this.ctx.currentTime, RAMP); }

  /** Each stem's level right now, 0..1 (for the meters), after its volume and EQ. */
  meters(): Record<StemName, number> {
    const out = {} as Record<StemName, number>;
    for (const s of STEMS) {
      if (!this.isOn || !this.names.includes(s)) { out[s] = 0; continue; }
      this.strips[s].meter.getFloatTimeDomainData(this.meterBuf);
      let sq = 0;
      for (let i = 0; i < this.meterBuf.length; i++) sq += this.meterBuf[i] * this.meterBuf[i];
      const db = 20 * Math.log10(Math.sqrt(sq / this.meterBuf.length) + 1e-9);
      out[s] = Math.max(0, Math.min(1, (db + 60) / 60));        // -60 dB .. 0 dB
    }
    return out;
  }

  destroy() {
    this.pause();
    this.dead = true;
    this.output.disconnect();
    for (const s of STEMS) { const st = this.strips[s]; [st.gain, st.low, st.mid, st.high, st.meter].forEach((n) => n.disconnect()); }
    this.ready.clear();
    this.loading.clear();
  }

  // ---------------------------------------------------------------- internals

  private load(k: number): Promise<Chunk> {
    if (k < 0 || k >= this.manifest.chunks) return Promise.reject(new Error("no such chunk"));
    const have = this.ready.get(k);
    if (have) return Promise.resolve(have);
    let p = this.loading.get(k);
    if (!p) {
      p = (async () => {
        const decoded = await Promise.all(this.names.map(async (s) => this.ctx.decodeAudioData(await this.fetchChunk(s, k))));
        const chunk = Object.fromEntries(this.names.map((s, i) => [s, decoded[i]])) as Chunk;
        if (!this.dead) this.ready.set(k, chunk);
        return chunk;
      })().finally(() => this.loading.delete(k));
      this.loading.set(k, p);
    }
    return p;
  }

  /** Starts chunk [k] for every stem at song time [from] (ctx time follows from startCtx/startPos). */
  private schedule(k: number, bufs: Chunk, from: number, fadeIn: boolean) {
    const [, end] = chunkSpan(k, this.manifest);
    const last = k >= this.manifest.chunks - 1;
    const when = this.startCtx + (from - this.startPos);
    const ctxEnd = when + (end - from);
    const sources: AudioBufferSourceNode[] = [];
    const late = Math.max(0, this.ctx.currentTime - when);     // one value for every stem: they stay locked
    for (const s of this.names) {
      const buf = bufs[s];
      const offset = from - fileStart(k, this.manifest);
      const length = Math.max(0, Math.min(buf.duration - offset, end - from + (last ? 0 : XF)));
      const src = this.ctx.createBufferSource();
      src.buffer = buf;
      const fade = this.ctx.createGain();
      src.connect(fade).connect(this.strips[s].gain);
      if (fadeIn) { fade.gain.setValueAtTime(0, when); fade.gain.linearRampToValueAtTime(1, when + XF); }
      if (!last) { fade.gain.setValueAtTime(1, ctxEnd); fade.gain.linearRampToValueAtTime(0, ctxEnd + XF); }
      src.onended = () => { src.disconnect(); fade.disconnect(); };
      src.start(when + late, offset + late, Math.max(0, length - late));
      sources.push(src);
    }
    this.playing.push({ k, end, sources });
  }

  private tick() {
    if (!this.isOn || this.dead) return;
    const t = this.currentTime();
    if (t >= this.duration - 0.01) {
      this.pause();
      this.pos = this.duration;
      this.ev.onEnded();
      return;
    }
    // chunks that finished
    this.playing = this.playing.filter((p) => p.end + XF + 0.2 > t);
    const lastPlaying = this.playing[this.playing.length - 1];
    if (!lastPlaying) { this.start(t); return; }            // fell behind (the next chunk wasn't here): wait for it
    const next = lastPlaying.k + 1;
    if (next < this.manifest.chunks && lastPlaying.end - t < AHEAD) {
      const bufs = this.ready.get(next);
      if (bufs) {
        this.schedule(next, bufs, lastPlaying.end, true);
        this.load(next + 1).catch(() => {});
      } else this.load(next).catch((e) => { if (this.isOn) { this.pause(); this.ev.onError(e); } });
    }
    // keep only what's playing and what's next
    const keep = new Set(this.playing.map((p) => p.k));
    const top = Math.max(...keep);
    for (const k of this.ready.keys()) if (!keep.has(k) && k !== top + 1 && k !== top + 2) this.ready.delete(k);
  }

  private stopSources() {
    for (const p of this.playing) for (const s of p.sources) { try { s.stop(); } catch { /* not started */ } }
    this.playing = [];
  }
}
