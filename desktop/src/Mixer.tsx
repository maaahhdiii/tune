// The instrument mixer (Now Playing bar → mixer button): the song playing here, split into vocals, drums,
// bass, guitar, piano and other, each with on/off, volume 0–150 %, mute, solo, a 3-band EQ and a live meter.
import { useEffect, useRef, useState } from "react";
import { artOf, isAdmin } from "./api";
import { view } from "./connect";
import { Icon } from "./icons";
import { mixer, mixerActions } from "./mixerState";
import * as P from "./player";
import { EQ_DB, QUIET_DB, STEM_HINT, STEM_LABEL, STEMS, splitEstimate, stemGains, stemList, stemsIn, VOL_MAX, type StemName } from "./stemsApi";
import { useStore } from "./store";
import { nav } from "./util";

export function StemIcon({ stem, size = 22 }: { stem: StemName; size?: number }) {
  if (stem === "vocals") return <Icon name="mic" size={size} />;
  if (stem === "other") return <Icon name="equalizer" size={size} />;
  const common = { width: size, height: size, viewBox: "0 0 24 24", fill: "none", stroke: "currentColor", strokeWidth: 1.8,
    strokeLinecap: "round" as const, strokeLinejoin: "round" as const, "aria-hidden": true };
  if (stem === "drums") return (
    <svg {...common}><ellipse cx="12" cy="10" rx="8" ry="3" /><path d="M4 10v5.5c0 1.7 3.6 3 8 3s8-1.3 8-3V10" /><path d="M7 3.5l4 5M17 3.5l-4 5" /></svg>
  );
  if (stem === "piano") return (
    <svg {...common}><rect x="3" y="5" width="18" height="14" rx="1.5" /><path d="M7.5 12.5V19M12 12.5V19M16.5 12.5V19" />
      <path d="M6.3 5v7.5h2.4V5M10.8 5v7.5h2.4V5M15.3 5v7.5h2.4V5" fill="currentColor" /></svg>
  );
  if (stem === "bass") return (
    <svg {...common}><path d="M11.3 11.2c-1.1-.4-2.4-.2-3.3.6-.5.5-.7 1-.8 1.6-.7.1-1.3.3-1.8.8-1.2 1.2-1.1 3.4.4 4.9s3.7 1.6 4.9.4c.5-.5.7-1.1.8-1.8.6-.1 1.1-.3 1.6-.8.8-.9 1-2.2.6-3.3" />
      <path d="M11 13l9.5-9.5M19 2.5l2.5 2.5" /><circle cx="9" cy="15" r="1" /></svg>
  );
  return (      // guitar
    <svg {...common}><path d="M12.8 8.8c-1.4-.6-3.1-.3-4.2.8-.6.6-.9 1.3-1 2-.9.1-1.7.4-2.3 1-1.6 1.6-1.4 4.4.5 6.3s4.7 2.1 6.3.5c.6-.6.9-1.4 1-2.3.7-.1 1.4-.4 2-1 1.1-1.1 1.4-2.8.8-4.2" />
      <path d="M12 12l6.5-6.5M17.5 3.5l3 3" /><circle cx="10" cy="14" r="1.4" /></svg>
  );
}

const pct = (v: number) => `${Math.round(v * 100)} %`;
const db = (v: number) => `${v > 0 ? "+" : ""}${v.toFixed(0)} dB`;

export function StemsPage() {
  const m = useStore(mixer);
  const v = useStore(view);
  const active = useStore(P.stemsOn);
  useEffect(() => { mixerActions.refreshStatus(); mixerActions.refreshSong(); mixerActions.loadPresets(); }, []);
  const song = v.song;
  const st = m.info?.state;

  return (
    <div className="page mixer-page">
      <header className="mx-head">
        {song && <img className="mx-art" src={artOf(song, 160)} alt="" />}
        <div className="mx-title">
          <span className="small muted">Instrument mixer</span>
          <h1>{song ? song.title : "Nothing playing"}</h1>
          {song && <span className="muted">{song.artist}</span>}
        </div>
      </header>

      {!song ? <Empty title="Play a song to use the mixer" text="Then split it into its parts (vocals, drums, bass and the rest) and mix them while it plays." />
        : v.remote ? <Empty title={`Playing on ${v.remote.name}`} text="The mixer works for music playing on this computer. Play here to use it." />
        : m.loading || !m.info ? <p className="muted mx-pad">Checking this song…</p>
        : st === "completed" ? <Desk active={active === m.songId} />
        : st === "queued" || st === "processing" ? <Splitting />
        : <SplitOffer />}
    </div>
  );
}

function Empty({ title, text }: { title: string; text: string }) {
  return <div className="mx-card mx-empty"><Icon name="mixer" size={40} /><h3>{title}</h3><p className="muted">{text}</p></div>;
}

function StemRow() {
  const names = useStore(mixer).status?.stems ?? STEMS;
  return <div className="mx-stem-row">{names.map((s) => <span key={s} title={STEM_LABEL[s]}><StemIcon stem={s} size={26} /></span>)}</div>;
}

function SplitOffer() {
  const m = useStore(mixer);
  const v = useStore(view);
  const info = m.info!;
  const est = splitEstimate(v.song?.duration, m.status?.worker.secondsPerMinute);
  const failed = info.state === "failed";
  return (
    <div className="mx-card mx-offer">
      <StemRow />
      <h3>{failed ? "Splitting this song didn't work" : "Split this song into instruments"}</h3>
      <p className="muted">{failed ? info.message : `Your server separates it into ${stemList(m.status?.stems ?? STEMS)}, on its own processor. The song keeps playing normally meanwhile, and the stems are kept, so it happens once per song.`}</p>
      {!failed && m.status?.worker.model?.startsWith("dsp") && (
        <p className="small muted">Made with signal processing, not AI: the voice is found as what doesn't repeat in the centre, drums as short hits, bass as the low notes. It's rougher than an AI split, and guitar and piano stay in Other.</p>
      )}
      {info.available ? (
        <button className="save-btn" onClick={() => mixerActions.split()}>{failed ? "Try again" : "Split this song"}</button>
      ) : (
        <div className="mx-unavailable">
          <Icon name="info" size={18} />
          <span>{info.reason ?? "Instrument separation isn't available on this server."}
            {isAdmin() && <> <a onClick={() => nav.go({ name: "settings" })}>Settings → Your server</a> shows why.</>}</span>
        </div>
      )}
      {info.available && m.status?.worker.waiting && (
        <div className="mx-unavailable"><Icon name="info" size={18} /><span>{m.status.worker.waiting} The song waits in line until then.</span></div>
      )}
      {info.available && est && <p className="small muted">Takes {est} on your server.</p>}
    </div>
  );
}

function Splitting() {
  const m = useStore(mixer);
  const info = m.info!;
  const p = Math.round((info.progress ?? 0) * 100);
  return (
    <div className="mx-card mx-offer">
      <StemRow />
      <h3>{info.state === "queued" ? "Waiting for your server" : `Splitting… ${p} %`}</h3>
      <div className="mx-progress"><i style={{ width: `${info.state === "queued" ? 0 : p}%` }} /></div>
      <p className="muted">{info.message ?? ""}. You can keep listening; the mixer opens here when it's done.</p>
      <button className="get-btn" onClick={() => mixerActions.cancel()}>Cancel</button>
    </div>
  );
}

function Desk({ active }: { active: boolean }) {
  const m = useStore(mixer);
  const levels = new Map(m.info?.manifest?.stems.map((s) => [s.name, s.levelDb]));
  const gains = stemGains(m.mix);
  const names = stemsIn(m.info?.manifest);
  const allMuted = names.every((s) => m.mix.stems[s].mute);
  const meterRefs = useRef<Partial<Record<StemName, HTMLDivElement | null>>>({});
  useEffect(() => {
    let raf = 0;
    const draw = () => {
      const lv = P.stemMeters();
      for (const s of STEMS) {
        const el = meterRefs.current[s];
        if (el) el.style.setProperty("--level", String(lv ? lv[s] : 0));
      }
      raf = requestAnimationFrame(draw);
    };
    raf = requestAnimationFrame(draw);
    return () => cancelAnimationFrame(raf);
  }, []);

  return (
    <>
      <div className="mx-bar">
        <label className="mx-switch">
          <button role="switch" aria-checked={m.mix.enabled} aria-label="Separated playback" className={"toggle" + (m.mix.enabled ? " on" : "")}
            onClick={() => mixerActions.enable(!m.mix.enabled)}><i /></button>
          <span><b>Separated playback</b><span className="small muted">{active ? "You're hearing the mixer" : m.mix.enabled ? "Starting…" : "You're hearing the original"}</span></span>
        </label>
        <div className="mx-master">
          <Icon name="volume" size={18} />
          <input type="range" min={0} max={VOL_MAX} step={0.01} value={m.mix.master} aria-label="Master volume"
            onChange={(e) => mixerActions.master(Number(e.target.value))} onDoubleClick={() => mixerActions.master(1)} />
          <span className="mx-val">{pct(m.mix.master)}</span>
        </div>
        <div className="mx-actions">
          <button className={"pill small" + (allMuted ? " on" : "")} onClick={() => mixerActions.muteAll()}>{allMuted ? "Unmute all" : "Mute all"}</button>
          <button className="pill small" onClick={() => mixerActions.reset()} disabled={mixerActions.isDefault()}>Reset</button>
          <button className="pill small" onClick={() => mixerActions.restoreOriginal()} title="Separated playback off, and this song's mix forgotten">Restore original</button>
          <Presets />
        </div>
      </div>

      <div className={"mx-strips" + (active ? "" : " idle")}>
        {names.map((s) => {
          const x = m.mix.stems[s];
          const quiet = (levels.get(s) ?? 0) < QUIET_DB;
          const silent = gains[s] === 0;
          return (
            <section key={s} className={"mx-strip" + (x.on ? "" : " off") + (silent ? " silent" : "") + (x.solo ? " solo" : "")}>
              <div className="mx-strip-head" title={STEM_HINT[s]}>
                <span className="mx-icon"><StemIcon stem={s} /></span>
                <button className={"mx-power" + (x.on ? " on" : "")} aria-label={x.on ? `Turn ${STEM_LABEL[s]} off` : `Turn ${STEM_LABEL[s]} on`}
                  aria-pressed={x.on} title={x.on ? "On" : "Off"} onClick={() => mixerActions.stem(s, { on: !x.on })}><Icon name="power" size={16} /></button>
              </div>
              <b className="mx-name" title={STEM_HINT[s]}>{STEM_LABEL[s]}</b>
              <p className="mx-quiet" title={quiet ? "The model found very little of this instrument in the song. What it missed may be in Other." : undefined}>
                {quiet ? "Barely found in this song" : ""}</p>
              <div className="mx-fader-wrap">
                <div className="mx-meter" ref={(el) => { meterRefs.current[s] = el; }}><i /></div>
                <input className="mx-fader" type="range" min={0} max={VOL_MAX} step={0.01} value={x.vol} aria-label={`${STEM_LABEL[s]} volume`}
                  onChange={(e) => mixerActions.stem(s, { vol: Number(e.target.value) })} onDoubleClick={() => mixerActions.stem(s, { vol: 1 })} />
                <div className="mx-scale"><span>150</span><span>100</span><span>50</span><span>0</span></div>
              </div>
              <span className="mx-val">{pct(x.vol)}</span>
              <div className="mx-ms">
                <button className={"mx-m" + (x.mute ? " on" : "")} aria-pressed={x.mute} title="Mute" onClick={() => mixerActions.stem(s, { mute: !x.mute })}>M</button>
                <button className={"mx-s" + (x.solo ? " on" : "")} aria-pressed={x.solo} title="Solo" onClick={() => mixerActions.stem(s, { solo: !x.solo })}>S</button>
              </div>
              <div className="mx-eq">
                {(["high", "mid", "low"] as const).map((b) => (
                  <label key={b} className="mx-eq-band" title="Double-click: back to 0 dB">
                    <span>{b === "high" ? "High" : b === "mid" ? "Mid" : "Low"}</span>
                    <input type="range" min={-EQ_DB} max={EQ_DB} step={0.5} value={x.eq[b]} aria-label={`${STEM_LABEL[s]} ${b} EQ`}
                      onChange={(e) => mixerActions.stem(s, { eq: { ...x.eq, [b]: Number(e.target.value) } })}
                      onDoubleClick={() => mixerActions.stem(s, { eq: { ...x.eq, [b]: 0 } })} />
                    <em>{db(x.eq[b])}</em>
                  </label>
                ))}
              </div>
            </section>
          );
        })}
        {!active && (
          <div className="mx-idle-note">
            <p><b>{m.mix.enabled ? "Getting the stems ready…" : "You're hearing the original song"}</b></p>
            {!m.mix.enabled && <button className="save-btn" onClick={() => mixerActions.enable(true)}>Play separated</button>}
          </div>
        )}
      </div>

      <p className="small muted mx-foot">
        {m.info?.manifest?.model?.startsWith("dsp")
          ? "Split on your server with signal processing (no AI): rougher than an AI split, and guitar and piano are in Other."
          : `Split on your server by ${m.info?.manifest?.model ?? "htdemucs_6s"} (Demucs). It hears six parts; guitar and piano are the hardest for it, so some of them can end up in Other.`}
        {" "}Your mix is saved for this song{m.saved ? "" : " when you change something"}.
      </p>
    </>
  );
}

function Presets() {
  const m = useStore(mixer);
  const [open, setOpen] = useState(false);
  const [name, setName] = useState("");
  const ref = useRef<HTMLDivElement>(null);
  useEffect(() => {
    if (!open) return;
    const away = (e: MouseEvent) => { if (!ref.current?.contains(e.target as Node)) setOpen(false); };
    document.addEventListener("mousedown", away);
    return () => document.removeEventListener("mousedown", away);
  }, [open]);
  const save = () => { const n = name.trim(); if (n) { mixerActions.savePreset(n); setName(""); } };
  return (
    <div className="mx-presets" ref={ref}>
      <button className={"pill small" + (open ? " on" : "")} onClick={() => setOpen(!open)} aria-expanded={open}>Presets ▾</button>
      {open && (
        <div className="popup mx-preset-menu">
          {m.presets.length === 0 && <p className="small muted mx-pad">No presets yet. Save this mix to use it on other songs.</p>}
          {m.presets.map((p) => (
            <div key={p.name} className="mx-preset">
              <button className="mx-preset-name" onClick={() => { mixerActions.applyPreset(p); setOpen(false); }} title="Use on this song">{p.name}</button>
              <button className="icon-btn" aria-label={`Delete ${p.name}`} title="Delete" onClick={() => mixerActions.deletePreset(p.name)}><Icon name="close" size={16} /></button>
            </div>
          ))}
          <div className="mx-preset-save">
            <input value={name} maxLength={40} placeholder="Save this mix as…" onChange={(e) => setName(e.target.value)}
              onKeyDown={(e) => { if (e.key === "Enter") save(); }} aria-label="Preset name" />
            <button className="pill small" disabled={!name.trim()} onClick={save}>Save</button>
          </div>
        </div>
      )}
    </div>
  );
}
