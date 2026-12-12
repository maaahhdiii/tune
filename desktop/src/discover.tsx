// Discovery on the PC: Made for you (mixes built by the server from your listening, the same all day),
// Your stats (Spotify Wrapped, any time) and playlists from a sentence. Server side: listening.py.
import { useState, type FormEvent } from "react";
import { coverUrl, sync } from "./api";
import { controls, notices, view } from "./connect";
import { Icon } from "./icons";
import { listMenu, showMenu } from "./menu";
import { Cover, Failed, Loading, PlayFab, Section, TrackTable } from "./pages";
import { bumpPlaylists, server, toSong, trackOf, type SSong } from "./server";
import { useStore } from "./store";
import { formatTotal, headerColor, nav, useAsync } from "./util";

export interface Mix { id: string; title: string; kind: "daily" | "discover" | "radar" | "repeat"; genre?: string; subtitle: string; songs: SSong[] }
const TZ = Intl.DateTimeFormat().resolvedOptions().timeZone;
const today = () => new Date().toDateString();
export const loadMixes = () => sync<{ mixes: Mix[] }>(`library/mixes?tz=${encodeURIComponent(TZ)}`).then((r) => r.mixes);

/** Spotify's mix colours: each Daily Mix has its own. */
const MIX_COLORS = ["#e8115b", "#1e3264", "#148a08", "#8d67ab", "#e13300", "#477d95"];
function mixColor(m: Mix) {
  if (m.kind === "discover") return "#0d73ec";
  if (m.kind === "radar") return "#8c1932";
  if (m.kind === "repeat") return "#d84000";
  return MIX_COLORS[(Number(m.id.split(":")[1]) - 1) % MIX_COLORS.length];
}

/** A mix's picture: its first song's cover with the mix's name on a coloured band, like Spotify's. */
function MixArt({ m, size }: { m: Mix; size?: number }) {
  const first = m.songs.find((s) => s.coverArt);
  return (
    <div className="mix-art" style={{ ["--mix" as string]: mixColor(m), width: size, height: size }}>
      {first ? <img src={coverUrl(first.coverArt, 300)} alt="" draggable={false} /> : <Cover />}
      <span className="mix-band" />
      <span className="mix-name">{m.title}</span>
    </div>
  );
}

const playMix = (m: Mix, at = 0) => controls.play(m.songs.map(toSong), at, { contextName: m.title, contextId: `mix:${m.id}` });

/** Made for you on Home. */
export function MadeForYou() {
  const res = useAsync(`mixes:${today()}`, loadMixes);
  const mixes = res.data ?? [];
  if (!mixes.length) return null;
  return (
    <Section title="Made for you">
      {mixes.map((m) => (
        <div key={m.id} className="card" onClick={() => nav.go({ name: "mix", id: m.id })}>
          <div className="card-art"><MixArt m={m} /><PlayFab onClick={() => playMix(m)} /></div>
          <div className="card-title">{m.title}</div>
          <div className="card-sub">{m.subtitle}</div>
        </div>
      ))}
    </Section>
  );
}

export function MixPage({ id }: { id: string }) {
  const res = useAsync(`mixes:${today()}`, loadMixes);
  const v = useStore(view);
  if (!res.data) return res.error ? <Failed message={res.error} /> : <Loading />;
  const m = res.data.find((x) => x.id === id);
  if (!m) return <Failed message="This mix isn't here today. Your mixes change every day." />;
  const tracks = m.songs.map(trackOf);
  const ctx = { name: m.title, id: `mix:${m.id}` };
  const playingHere = v.contextId === ctx.id;
  const total = m.songs.reduce((t, s) => t + (s.duration ?? 0), 0) * 1000;
  return (
    <div className="page collection" style={{ ["--hdr" as string]: mixColor(m) }}>
      <header className="hero">
        <MixArt m={m} size={232} />
        <div className="hero-text">
          <span className="kind">Playlist</span>
          <h1>{m.title}</h1>
          <p className="hero-desc">{m.subtitle}</p>
          <span className="meta"><b>Made for {getUser()}</b> • {m.songs.length} songs{total ? `, ${formatTotal(total)}` : ""}</span>
        </div>
      </header>
      <div className="actions">
        <PlayFab big playing={playingHere && v.isPlaying} onClick={() => playingHere ? controls.togglePlay() : playMix(m)} />
        <SaveCopy name={m.title} songs={m.songs} />
        <button className="icon-btn" title="More options" onClick={(e) => showMenu(e, listMenu(m.songs.map(toSong)))}><Icon name="more" size={32} /></button>
      </div>
      <TrackTable tracks={tracks} ctx={ctx} />
    </div>
  );
}

const getUser = () => { try { return JSON.parse(localStorage.getItem("tune.session") || "{}").username ?? "you"; } catch { return "you"; } };

/** Saves a mix or a prompt playlist as a playlist of yours on the server. */
function SaveCopy({ name, songs }: { name: string; songs: SSong[] }) {
  const [busy, setBusy] = useState(false);
  return (
    <button className="icon-btn" title="Save to Your Library" disabled={busy || !songs.length} onClick={async () => {
      setBusy(true);
      try {
        const p = await server.createPlaylist(name);
        if (p) await server.setPlaylistSongs(p.id, songs.map((s) => s.id));
        bumpPlaylists();
        notices.set(`Saved “${name}” to Your Library`);
      } catch { notices.set("Couldn't save the playlist"); }
      setBusy(false);
    }}><Icon name="addCircle" size={32} /></button>
  );
}

// ---------------------------------------------------------------- Your stats

interface Stats {
  minutes: number; plays: number; songs: number; artists: number; days: number; since: string | null;
  topSongs: (SSong & { plays: number; minutes: number })[];
  topArtists: { name: string; artistId?: string; coverArt?: string; plays: number; minutes: number }[];
  topGenres: { name: string; plays: number; minutes: number }[];
  byHour: number[];
}
const RANGES = [["month", "Last 4 weeks"], ["6months", "Last 6 months"], ["year", "This year"], ["all", "All time"]] as const;

export function StatsPage() {
  const [range, setRange] = useState<string>("month");
  const res = useAsync(`stats:${range}`, () => sync<Stats>(`library/stats?range=${range}&tz=${encodeURIComponent(TZ)}`));
  const s = res.data;
  const v = useStore(view);
  const peak = s ? Math.max(1, ...s.byHour) : 1;
  const topHour = s ? s.byHour.indexOf(Math.max(...s.byHour)) : 0;
  const ctx = { name: "Your top songs", id: `stats:${range}` };
  return (
    <div className="page stats">
      <h1 className="page-title">Your stats</h1>
      <p className="muted page-lead">What you've listened to on Tune, on the phone and this computer (private sessions aren't counted).</p>
      <div className="pills">
        {RANGES.map(([k, label]) => <button key={k} className={"pill" + (range === k ? " on" : "")} onClick={() => setRange(k)}>{label}</button>)}
      </div>
      {!s ? (res.error ? <Failed message={res.error} /> : <Loading />) : s.plays === 0 ? (
        <p className="muted">Nothing yet for this time. Songs count after 30 seconds of listening.</p>
      ) : <>
        <div className="stat-tiles">
          <div className="stat-tile big"><span className="stat-n">{s.minutes.toLocaleString()}</span><span>minutes listened</span></div>
          <div className="stat-tile"><span className="stat-n">{s.plays.toLocaleString()}</span><span>plays</span></div>
          <div className="stat-tile"><span className="stat-n">{s.songs.toLocaleString()}</span><span>different songs</span></div>
          <div className="stat-tile"><span className="stat-n">{s.artists.toLocaleString()}</span><span>artists</span></div>
          <div className="stat-tile"><span className="stat-n">{s.days.toLocaleString()}</span><span>days with music</span></div>
        </div>

        {s.topArtists.length > 0 && <>
          <h2 className="sub-h">Top artists</h2>
          <ol className="stat-artists">
            {s.topArtists.slice(0, 5).map((a, i) => (
              <li key={a.name + i} onClick={() => a.artistId && nav.go({ name: "search", q: a.name })}>
                <span className="stat-rank">{i + 1}</span>
                <Cover src={coverUrl(a.coverArt, 160)} round size={72} icon="person" />
                <span className="li-text"><span className="li-title">{a.name}</span><span className="li-sub">{a.minutes} min • {a.plays} plays</span></span>
              </li>
            ))}
          </ol>
        </>}

        {s.topSongs.length > 0 && <>
          <div className="stat-head">
            <h2 className="sub-h">Top songs</h2>
            <PlayFab playing={v.contextId === ctx.id && v.isPlaying}
              onClick={() => controls.play(s.topSongs.map(toSong), 0, { contextName: ctx.name, contextId: ctx.id })} />
            <SaveCopy name={`Your top songs: ${RANGES.find(([k]) => k === range)![1].toLowerCase()}`} songs={s.topSongs} />
          </div>
          <TrackTable tracks={s.topSongs.slice(0, 10).map(trackOf)} ctx={ctx} />
        </>}

        <div className="stat-cols">
          {s.topGenres.length > 0 && <div>
            <h2 className="sub-h">Top genres</h2>
            {s.topGenres.map((g) => (
              <div key={g.name} className="stat-bar" onClick={() => nav.go({ name: "genre", id: g.name })}>
                <span>{g.name}</span>
                <i style={{ width: `${(g.minutes / Math.max(1, s.topGenres[0].minutes)) * 100}%` }} />
                <span className="muted small">{g.minutes} min</span>
              </div>
            ))}
          </div>}
          <div>
            <h2 className="sub-h">When you listen</h2>
            <div className="hours" title={`Most around ${topHour}:00`}>
              {s.byHour.map((m, h) => <i key={h} style={{ height: `${(m / peak) * 100}%` }} title={`${h}:00 – ${m} min`} className={h === topHour ? "top" : ""} />)}
            </div>
            <div className="hours-axis muted small"><span>0</span><span>6</span><span>12</span><span>18</span><span>23</span></div>
            <p className="muted small">You listen most around {topHour}:00.</p>
          </div>
        </div>
      </>}
    </div>
  );
}

// ---------------------------------------------------------------- a playlist from a sentence

interface PromptResult { title: string; understood: string[]; songs: SSong[] }
const IDEAS = ["chill 90s rock", "upbeat songs for a road trip", "my favourites from this year", "songs like Måneskin", "rainy night jazz, 40 songs", "rock I haven't heard"];

export function PromptPage({ q }: { q: string }) {
  const [text, setText] = useState(q);
  const [again, setAgain] = useState(0);
  const res = useAsync<PromptResult>(q ? `prompt:${q}:${again}` : null,
    () => sync<PromptResult>("library/prompt-playlist", { method: "POST", body: { prompt: q } }));
  const v = useStore(view);
  const submit = (e: FormEvent) => { e.preventDefault(); if (text.trim()) nav.go({ name: "prompt", q: text.trim() }); };
  const r = res.data;
  const ctx = { name: r?.title ?? "", id: `prompt:${q}` };
  return (
    <div className="page prompt" style={{ ["--hdr" as string]: headerColor(q || "prompt") }}>
      <h1 className="page-title">Playlist from a prompt</h1>
      <p className="muted page-lead">Describe what you want to hear: a mood, a genre, an artist, a decade, or “songs I haven't heard”. Tune picks from your server.</p>
      <form className="prompt-box" onSubmit={submit}>
        <Icon name="sparkle" size={20} />
        <input autoFocus value={text} maxLength={300} placeholder="e.g. chill 90s rock for a rainy night" onChange={(e) => setText(e.target.value)} />
        <button className="save-btn" disabled={!text.trim()}>Create</button>
      </form>
      {!q && <div className="pills">{IDEAS.map((i) => <button key={i} className="pill" onClick={() => nav.go({ name: "prompt", q: i })}>{i}</button>)}</div>}
      {q && (!r ? (res.error ? <Failed message={res.error} /> : <Loading />) : <>
        <div className="prompt-head">
          <h2>{r.title}</h2>
          <p className="muted small">{r.songs.length} songs • {r.understood.join(" • ")}</p>
        </div>
        <div className="actions">
          <PlayFab big playing={v.contextId === ctx.id && v.isPlaying}
            onClick={() => controls.play(r.songs.map(toSong), 0, { contextName: r.title, contextId: ctx.id })} />
          <SaveCopy name={r.title} songs={r.songs} />
          <button className="icon-btn" title="Make another" onClick={() => setAgain((n) => n + 1)}><Icon name="refresh" size={28} /></button>
        </div>
        <TrackTable tracks={r.songs.map(trackOf)} ctx={ctx} />
      </>)}
    </div>
  );
}
