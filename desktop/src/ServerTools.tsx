// Your server's tools on the PC: Missing music, Downloads, Import playlists, and the "Your server" part of Settings.
// Anyone signed in can look; changing things (downloading, settings, imports) is for the server's admins, as on the phone.
import { useEffect, useRef, useState, type ComponentType, type ReactNode } from "react";
import { isAdmin } from "./api";
import { notices } from "./connect";
import { Icon } from "./icons";
import { showMenu, type MenuItem } from "./menu";
import { STEMS, stemList, stemsApi } from "./stemsApi";
import { Cover, Failed, Loading } from "./pages";
import {
  albumDownloadable, cancelSong, canGetSong, confidenceLabel, decide, importFile, importHistory, importLink, intervalLabel,
  isYoutubeLink, jobLabel, matchNow, missingAlbums, missingArtists, missingSummary, missingTracks, PACES, putServerSettings,
  relTime, requestSongs, retrySong, serverSettings, songJobs, songLink, songsSummary, sourcesLabel, stateLabel, SYNC_INTERVALS,
  syncNow, syncStatus, type FileImportResult, type MissingAlbum, type MissingArtist, type MissingTrack, type Page, type SongJob,
  type Tone,
} from "./serverApi";
import { invalidate, nav, useAsync } from "./util";

const fail = (e: unknown) => notices.set((e as Error)?.message || "Something went wrong");
const Label = ({ text, tone }: { text: string; tone: Tone }) => <span className={"tone-" + tone}>{text}</span>;

/** Re-renders every [ms] while [on] (live download progress). */
function useTicker(on: boolean, ms: number): number {
  const [n, setN] = useState(0);
  useEffect(() => {
    if (!on) return;
    const t = setInterval(() => setN((x) => x + 1), ms);
    return () => clearInterval(t);
  }, [on, ms]);
  return n;
}

/** Download with a choice of source: the server's order, only one source, or a YouTube link you paste. */
function sourceMenu(onSources: (s?: string[]) => void, onLink: () => void): MenuItem[] {
  return [
    { label: "Download from YouTube only", icon: "download", onClick: () => onSources(["youtube"]) },
    { label: "Download from Soulseek only", icon: "download", onClick: () => onSources(["soulseek"]) },
    { label: "Use a YouTube link…", icon: "link", onClick: onLink },
  ];
}

function LinkBox({ spotifyId, onDone }: { spotifyId?: string | null; onDone: () => void }) {
  const [url, setUrl] = useState("");
  const [busy, setBusy] = useState(false);
  const ok = isYoutubeLink(url);
  const save = async () => {
    setBusy(true);
    try { await songLink(url, spotifyId); notices.set("Downloading from that YouTube link"); onDone(); }
    catch (e) { fail(e); }
    setBusy(false);
  };
  return (
    <form className="st-link" onSubmit={(e) => { e.preventDefault(); if (ok) void save(); }}>
      <Icon name="link" size={16} />
      <input autoFocus placeholder="Paste a YouTube link to this song" value={url} onChange={(e) => setUrl(e.target.value)} />
      <button type="submit" className="create-btn" disabled={!ok || busy}>{busy ? "Saving…" : "Download"}</button>
      <button type="button" className="link-btn small" onClick={onDone}>Cancel</button>
    </form>
  );
}

// ---------------------------------------------------------------- Missing music

type MissingTab = "songs" | "albums" | "artists" | "review";
const STATE_FILTERS: [string | null, string][] = [[null, "All"], ["missing", "Not downloaded"], ["queued", "Waiting"],
  ["downloading", "Downloading"], ["unavailable", "Not found"], ["failed", "Failed"]];

export function MissingPage({ tab: startTab = "songs" }: { tab?: MissingTab }) {
  const [tab, setTab] = useState<MissingTab>(startTab);
  const [q, setQ] = useState("");
  const [query, setQuery] = useState("");          // the search actually asked for (a moment after typing stops)
  const [state, setState] = useState<string | null>(null);
  const [liked, setLiked] = useState(false);
  const [album, setAlbum] = useState<{ key: string; name: string } | null>(null);
  const [reload, setReload] = useState(0);
  useEffect(() => { const t = setTimeout(() => setQuery(q.trim()), 300); return () => clearTimeout(t); }, [q]);
  const summary = useAsync("missing:summary", missingSummary, reload);
  const refresh = () => { invalidate("missing:"); setReload((n) => n + 1); };
  const s = summary.data;
  const review = s?.states.needs_review ?? 0;
  const tabs: [MissingTab, string][] = [["songs", "Songs"], ["albums", "Albums"], ["artists", "Artists"], ["review", `Review (${review})`]];

  return (
    <div className="page server-tools">
      <h1 className="page-title">Missing music</h1>
      {s && (
        <>
          <p className="muted">{s.matched.toLocaleString()} of {s.tracks.toLocaleString()} songs from Spotify are in your library · {s.missing.toLocaleString()} missing
            {isAdmin() ? " · Songs download only when you ask: use Download on a song or an album." : ""}</p>
          <div className="st-bar" role="progressbar" aria-valuemin={0} aria-valuemax={s.tracks} aria-valuenow={s.matched}>
            <i style={{ width: `${s.tracks ? (100 * s.matched) / s.tracks : 0}%` }} />
          </div>
        </>
      )}
      <div className="st-tools">
        <div className="pills">{tabs.map(([t, l]) => <button key={t} className={"pill" + (tab === t ? " on" : "")} onClick={() => setTab(t)}>{l}</button>)}</div>
        <label className="st-search"><Icon name="search" size={16} />
          <input placeholder={tab === "albums" ? "Search albums" : tab === "artists" ? "Search artists" : "Search songs"} value={q} onChange={(e) => setQ(e.target.value)} />
        </label>
      </div>
      {tab === "songs" && (
        <div className="pills st-filters">
          {STATE_FILTERS.map(([v, l]) => <button key={l} className={"pill small" + (state === v ? " on" : "")} onClick={() => setState(v)}>{l}</button>)}
          <button className={"pill small" + (liked ? " on" : "")} onClick={() => setLiked(!liked)}>Liked Songs</button>
          {album && <button className="pill small on" onClick={() => setAlbum(null)}>{album.name} <Icon name="close" size={12} /></button>}
        </div>
      )}
      {tab === "songs" && <SongList key={`${query}|${state}|${liked}|${album?.key}|${reload}`} params={{ q: query, state, liked, album: album?.key }} onChange={refresh} />}
      {tab === "review" && <SongList key={`review|${query}|${reload}`} params={{ q: query, state: "needs_review" }} onChange={refresh} />}
      {tab === "albums" && <AlbumList key={`${query}|${reload}`} q={query} onChange={refresh}
        onOpen={(a) => { setAlbum({ key: a.key, name: a.album ?? a.artist }); setState(null); setTab("songs"); }} />}
      {tab === "artists" && <ArtistList key={query} q={query} onOpen={(a) => { setQ(a.artist); setState(null); setAlbum(null); setTab("songs"); }} />}
    </div>
  );
}

/** A paged list: the first 100, then "Show more". */
function usePaged<T>(load: (offset: number) => Promise<Page<T>>) {
  const [items, setItems] = useState<T[] | null>(null);
  const [total, setTotal] = useState(0);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const more = async (reset = false) => {
    setBusy(true);
    try {
      const p = await load(reset ? 0 : items?.length ?? 0);
      setItems((cur) => (reset || !cur ? p.items : [...cur, ...p.items]));
      setTotal(p.total);
      setError(null);
    } catch (e) { setError((e as Error).message); }
    setBusy(false);
  };
  // eslint-disable-next-line react-hooks/exhaustive-deps
  useEffect(() => { void more(true); }, []);
  return { items, total, error, busy, more: () => more(), reset: () => more(true) };
}

function Paged<T>({ p, empty, children }: { p: ReturnType<typeof usePaged<T>>; empty: string; children: (items: T[]) => ReactNode }) {
  if (p.error && !p.items) return <Failed message={p.error} />;
  if (!p.items) return <Loading />;
  if (!p.items.length) return <p className="muted st-empty">{empty}</p>;
  return (
    <>
      <div className="st-count small muted">{p.total.toLocaleString()} {p.total === 1 ? "item" : "items"}</div>
      {children(p.items)}
      {p.items.length < p.total && <button className="create-btn st-more" disabled={p.busy} onClick={p.more}>{p.busy ? "Loading…" : "Show more"}</button>}
    </>
  );
}

function SongList({ params, onChange }: { params: { q: string; state: string | null; liked?: boolean; album?: string | null }; onChange: () => void }) {
  const p = usePaged((offset) => missingTracks({ ...params, offset }));
  const [linkFor, setLinkFor] = useState<string | null>(null);
  const [busy, setBusy] = useState<string | null>(null);
  const admin = isAdmin();
  const get = async (t: MissingTrack, sources?: string[]) => {
    setBusy(t.spotifyId);
    try {
      const r = await requestSongs("track", t.spotifyId, sources);
      notices.set(r.queued ? `Getting “${t.title}” from ${sourcesLabel(sources)}` : r.note || "It's already on its way");
      onChange();
    } catch (e) { fail(e); }
    setBusy(null);
  };
  const judge = async (t: MissingTrack, songId: string, d: "approve" | "reject") => {
    try { await decide(t.spotifyId, songId, d); notices.set(d === "approve" ? "Saved: it's the same song" : "Saved: not this one"); onChange(); }
    catch (e) { fail(e); }
  };
  const empty = params.state === "needs_review" ? "Nothing to review." : params.q ? "No songs match your search." : "Nothing missing here.";
  return (
    <Paged p={p} empty={empty}>{(items) => (
      <div className="st-list">
        {items.map((t) => {
          const [label, tone] = stateLabel(t.state);
          return (
            <div key={t.spotifyId} className="st-row-wrap">
              <div className="st-row">
                <Cover src={t.image ?? undefined} size={44} />
                <div className="st-main">
                  <div className="st-title">{t.title}{t.liked && <Icon name="heart" size={12} className="accent st-heart" />}</div>
                  <div className="small muted ellipsis">{t.artists.join(", ")}{t.album ? ` · ${t.album}` : ""}</div>
                </div>
                <div className="st-state small"><Label text={label} tone={tone} />
                  {t.detail && <div className="faint ellipsis" title={t.detail}>{t.detail}</div>}</div>
                <div className="st-actions">
                  {admin && canGetSong(t.state) && (
                    <>
                      <button className="create-btn" disabled={busy === t.spotifyId} onClick={() => get(t)}>
                        <Icon name="download" size={16} />{busy === t.spotifyId ? "Starting…" : "Download"}</button>
                      <button className="icon-btn" aria-label={`More ways to get ${t.title}`}
                        onClick={(e) => showMenu(e, sourceMenu((s) => get(t, s), () => setLinkFor(t.spotifyId)))}><Icon name="more" size={18} /></button>
                    </>
                  )}
                </div>
              </div>
              {t.state === "needs_review" && (
                <div className="st-cands">
                  <div className="small muted">Is one of these the same song?</div>
                  {t.candidates.map((c) => (
                    <div key={c.song_id} className="st-cand">
                      <span className="ellipsis">{c.title} · {c.artist}{c.album ? ` · ${c.album}` : ""} <span className="faint">({Math.round(c.score * 100)}%)</span></span>
                      {admin && <>
                        <button className="create-btn" onClick={() => judge(t, c.song_id, "approve")}><Icon name="check" size={14} />Same song</button>
                        <button className="link-btn small" onClick={() => judge(t, c.song_id, "reject")}>Not it</button>
                      </>}
                    </div>
                  ))}
                </div>
              )}
              {t.state === "in_library" && confidenceLabel(t.confidence, t.method) && <div className="st-note small faint">{confidenceLabel(t.confidence, t.method)}</div>}
              {linkFor === t.spotifyId && <LinkBox spotifyId={t.spotifyId} onDone={() => { setLinkFor(null); onChange(); }} />}
            </div>
          );
        })}
      </div>
    )}</Paged>
  );
}

function AlbumList({ q, onOpen, onChange }: { q: string; onOpen: (a: MissingAlbum) => void; onChange: () => void }) {
  const p = usePaged((offset) => missingAlbums(q, offset));
  const admin = isAdmin();
  const get = async (a: MissingAlbum) => {
    try {
      const r = await requestSongs("album", a.spotifyAlbumId ?? a.key);
      notices.set(r.queued ? `Downloading ${r.queued} song${r.queued === 1 ? "" : "s"} of “${a.album}”` : r.note || "Already on their way");
      onChange();
    } catch (e) { fail(e); }
  };
  return (
    <Paged p={p} empty={q ? "No albums match your search." : "No albums are missing songs."}>{(items) => (
      <div className="st-list">
        {items.map((a) => {
          const n = albumDownloadable(a);
          const [label, tone] = stateLabel(a.state);
          return (
            <div key={a.key} className="st-row clickable" onClick={() => onOpen(a)}>
              <Cover src={a.image ?? undefined} size={56} icon="music" />
              <div className="st-main">
                <div className="st-title">{a.album || "Songs without an album"}</div>
                <div className="small muted ellipsis">{a.artist} · {a.missing} of {a.tracks} missing{a.liked ? ` · ${a.liked} liked` : ""}</div>
              </div>
              <div className="st-state small"><Label text={label} tone={tone} /></div>
              <div className="st-actions" onClick={(e) => e.stopPropagation()}>
                {admin && n > 0 && <button className="create-btn" onClick={() => get(a)}><Icon name="download" size={16} />Download {n}</button>}
              </div>
            </div>
          );
        })}
      </div>
    )}</Paged>
  );
}

function ArtistList({ q, onOpen }: { q: string; onOpen: (a: MissingArtist) => void }) {
  const p = usePaged((offset) => missingArtists(q, offset));
  return (
    <Paged p={p} empty={q ? "No artists match your search." : "No artists are missing songs."}>{(items) => (
      <div className="st-list">
        {items.map((a) => (
          <div key={a.key} className="st-row clickable" onClick={() => onOpen(a)}>
            <Cover src={a.image ?? undefined} size={56} round icon="person" />
            <div className="st-main">
              <div className="st-title">{a.artist}</div>
              <div className="small muted">{a.missing} of {a.tracks} songs missing · {a.albumCount} album{a.albumCount === 1 ? "" : "s"}{a.liked ? ` · ${a.liked} liked` : ""}</div>
            </div>
            <Icon name="forward" size={18} className="muted" />
          </div>
        ))}
      </div>
    )}</Paged>
  );
}

// ---------------------------------------------------------------- Downloads (the song jobs)

type JobsTab = "active" | "done" | "notfound" | "cancelled";
const JOB_TABS: [JobsTab, string, string[]][] = [
  ["active", "In progress", ["downloading", "searching", "queued"]], ["done", "Done", ["done"]],
  ["notfound", "Not found", ["not_found", "failed"]], ["cancelled", "Cancelled", ["cancelled"]],
];

export function DownloadsPage() {
  const [tab, setTab] = useState<JobsTab>("active");
  const [manual, setManual] = useState(0);
  const sum = useAsync(`songs:summary:${manual}`, songsSummary);
  const active = sum.data ? ["downloading", "searching", "queued"].reduce((n, s) => n + (sum.data!.counts[s] ?? 0), 0) : 0;
  const tick = useTicker(active > 0, 4000);
  const statuses = JOB_TABS.find(([t]) => t === tab)![2];
  const [jobs, setJobs] = useState<SongJob[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [linkFor, setLinkFor] = useState<number | null>(null);
  const live = useRef(0);
  useEffect(() => {
    const n = ++live.current;
    Promise.all(statuses.map((s) => songJobs(s, 200))).then(
      (lists) => { if (n === live.current) { setJobs(lists.flat()); setError(null); } },
      (e) => { if (n === live.current) setError(e.message); });
    if (tick) invalidate("songs:summary");
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [tab, tick, manual]);
  useEffect(() => { setJobs(null); }, [tab]);
  const refresh = () => { invalidate("songs:"); setManual((n) => n + 1); };
  const admin = isAdmin();
  const s = sum.data;
  const act = async (fn: () => Promise<unknown>, msg: string) => { try { await fn(); notices.set(msg); refresh(); } catch (e) { fail(e); } };

  return (
    <div className="page server-tools">
      <h1 className="page-title">Downloads</h1>
      {s && (
        <p className="muted">
          {s.auto ? `Missing songs download automatically, about ${s.perHour} an hour.` : "Songs download only when you ask for them."}
          {" "}{sourcesLabel(s.order)}{s.soulseek.configured ? (s.soulseek.loggedIn ? " · Soulseek connected" : " · Soulseek not connected") : ""}
          {s.freeGb != null ? ` · ${s.freeGb.toFixed(1)} GB free on the server` : ""}
        </p>
      )}
      {s?.youtubePaused && <p className="tone-amber small">YouTube asked to confirm the server isn't a bot, so YouTube downloads wait an hour.</p>}
      <div className="st-tools">
        <div className="pills">
          {JOB_TABS.map(([t, l, st]) => {
            const n = s ? st.reduce((x, k) => x + (s.counts[k] ?? 0), 0) : null;
            return <button key={t} className={"pill" + (tab === t ? " on" : "")} onClick={() => setTab(t)}>{l}{n != null ? ` (${n.toLocaleString()})` : ""}</button>;
          })}
        </div>
        <button className="icon-btn" aria-label="Refresh" onClick={refresh}><Icon name="refresh" size={18} /></button>
      </div>
      {error && !jobs ? <Failed message={error} /> : !jobs ? <Loading /> : !jobs.length ? (
        <p className="muted st-empty">{tab === "active" ? "Nothing is downloading. Use Download on a missing song, album or playlist." : "Nothing here."}</p>
      ) : (
        <div className="st-list">
          {jobs.length >= 200 && <div className="small muted st-count">Showing the latest 200</div>}
          {jobs.map((j) => {
            const [label, tone] = jobLabel(j);
            return (
              <div key={j.id} className="st-row-wrap">
                <div className="st-row">
                  <div className="st-main">
                    <div className="st-title">{j.title}</div>
                    <div className="small muted ellipsis">{j.artists.join(", ")}{j.album ? ` · ${j.album}` : ""}</div>
                  </div>
                  <div className="st-state small">
                    <Label text={label} tone={tone} />
                    {j.status === "downloading" && j.progress != null && <div className="st-bar thin"><i style={{ width: `${Math.round(j.progress * 100)}%` }} /></div>}
                    {j.message && j.status !== "done" && <div className="faint ellipsis" title={j.message}>{j.message}</div>}
                    {j.updatedAt && <div className="faint">{relTime(j.updatedAt)}</div>}
                  </div>
                  <div className="st-actions">
                    {admin && ["queued", "searching", "downloading"].includes(j.status) &&
                      <button className="link-btn small" onClick={() => act(() => cancelSong(j.id), `Cancelled “${j.title}”`)}>Cancel</button>}
                    {admin && ["not_found", "failed", "cancelled"].includes(j.status) && <>
                      <button className="create-btn" onClick={() => act(() => retrySong(j.id), `Trying “${j.title}” again`)}><Icon name="refresh" size={14} />Try again</button>
                      <button className="icon-btn" aria-label={`More ways to get ${j.title}`} onClick={(e) => showMenu(e,
                        sourceMenu((src) => act(() => retrySong(j.id, src), `Trying “${j.title}” on ${sourcesLabel(src)}`), () => setLinkFor(j.id)))}>
                        <Icon name="more" size={18} /></button>
                    </>}
                    {admin && j.status === "done" && <button className="icon-btn" aria-label={`Delete the file of ${j.title}`} title="Delete the downloaded file"
                      onClick={() => { if (confirm(`Delete the downloaded file of “${j.title}” from your server?`)) void act(() => cancelSong(j.id, true), `Deleted “${j.title}”`); }}>
                      <Icon name="trash" size={16} /></button>}
                  </div>
                </div>
                {j.tried.length > 0 && j.status !== "done" && <div className="st-note flush small faint">Tried: {j.tried.map((t) => `${t.source === "youtube" ? "YouTube" : "Soulseek"} (${t.result.replace(/_/g, " ")})`).join(", ")}</div>}
                {linkFor === j.id && <LinkBox spotifyId={j.spotifyId} onDone={() => { setLinkFor(null); refresh(); }} />}
              </div>
            );
          })}
        </div>
      )}
    </div>
  );
}

// ---------------------------------------------------------------- Import playlists

const FORMATS = "A Spotify data download (.zip or the Playlist JSON), an Exportify CSV, a JSON list, an M3U/M3U8 playlist or a text file with “artist - title” lines.";

export function ImportPage() {
  const admin = isAdmin();
  const [busy, setBusy] = useState(false);
  const [result, setResult] = useState<FileImportResult | null>(null);
  const [url, setUrl] = useState("");
  const [drag, setDrag] = useState(false);
  const [reload, setReload] = useState(0);
  const history = useAsync(admin ? `imports:history:${reload}` : null, importHistory);
  const fileInput = useRef<HTMLInputElement>(null);

  const send = async (f: File) => {
    if (f.size > 50 * 1048576) { notices.set("That file is too big (50 MB at most)."); return; }
    setBusy(true); setResult(null);
    try {
      const r = await importFile({ name: f.name, type: f.type, data: new Uint8Array(await f.arrayBuffer()) });
      setResult(r);
      const done = r.playlists.filter((p) => p.action !== "skipped");
      notices.set(`Imported ${done.length} playlist${done.length === 1 ? "" : "s"}. Matching with your library has started.`);
      setReload((n) => n + 1);
      invalidate("lib:"); invalidate("home");
    } catch (e) { fail(e); }
    setBusy(false);
  };
  const addLink = async () => {
    setBusy(true);
    try {
      const r = await importLink(url);
      if (["ok", "partial", "empty"].includes(r.status ?? "")) {
        notices.set(`Added “${r.name ?? "the playlist"}”. Its songs are being matched with your library.`);
        setUrl("");
        invalidate("lib:"); invalidate("home");
        if (r.playlistId) nav.go({ name: "playlist", id: r.playlistId });
      } else {
        notices.set(r.reason || "Spotify didn't share this playlist's songs");
      }
    } catch (e) { fail(e); }
    setBusy(false);
  };

  if (!admin) return <div className="page server-tools"><h1 className="page-title">Import playlists</h1><p className="muted">Only an administrator of your server can import playlists.</p></div>;
  return (
    <div className="page server-tools">
      <h1 className="page-title">Import playlists</h1>
      <p className="muted">Bring playlists into Tune. Their songs are matched with your library, and missing ones show in Missing music.</p>

      <section className="st-card">
        <h2>From a file</h2>
        <div className={"st-drop" + (drag ? " over" : "")}
          onDragOver={(e) => { e.preventDefault(); setDrag(true); }} onDragLeave={() => setDrag(false)}
          onDrop={(e) => { e.preventDefault(); setDrag(false); const f = e.dataTransfer.files[0]; if (f) void send(f); }}>
          <Icon name="playlistAdd" size={32} />
          <p>{busy ? "Importing…" : "Drop a file here, or"}</p>
          <button className="create-btn" disabled={busy} onClick={() => fileInput.current?.click()}>Choose a file</button>
          <input ref={fileInput} type="file" hidden accept=".zip,.csv,.json,.m3u,.m3u8,.txt"
            onChange={(e) => { const f = e.target.files?.[0]; e.target.value = ""; if (f) void send(f); }} />
          <p className="small muted">{FORMATS}</p>
        </div>
        {result && (
          <div className="st-list">
            {result.playlists.map((p, i) => (
              <div key={i} className="st-row">
                <div className="st-main">
                  <div className="st-title">{p.name}</div>
                  <div className="small muted">{p.action === "skipped" ? (p.reason || "Skipped") :
                    `${p.action === "updated" ? "Updated" : "Added"} · ${p.tracks} songs` + (p.duplicatesRemoved ? ` · ${p.duplicatesRemoved} duplicates removed` : "") + (p.skipped ? ` · ${p.skipped} lines not understood` : "")}</div>
                </div>
              </div>
            ))}
          </div>
        )}
      </section>

      <section className="st-card">
        <h2>From a Spotify link</h2>
        <p className="small muted">Paste the link of any public Spotify playlist (Share → Copy link to playlist).</p>
        <form className="st-link" onSubmit={(e) => { e.preventDefault(); if (url.trim()) void addLink(); }}>
          <Icon name="link" size={16} />
          <input placeholder="https://open.spotify.com/playlist/…" value={url} onChange={(e) => setUrl(e.target.value)} />
          <button type="submit" className="create-btn" disabled={busy || !url.trim()}>Add</button>
        </form>
      </section>

      {!!history.data?.length && (
        <section className="st-card">
          <h2>Earlier imports</h2>
          <div className="st-list">
            {history.data.map((h) => (
              <div key={h.id} className="st-row">
                <div className="st-main">
                  <div className="st-title">{h.file_name || "File"}</div>
                  <div className="small muted">{h.format} · {h.playlists} playlist{h.playlists === 1 ? "" : "s"} · {h.tracks} songs · {new Date(h.imported_at).toLocaleDateString()}</div>
                </div>
              </div>
            ))}
          </div>
        </section>
      )}
    </div>
  );
}

// ---------------------------------------------------------------- Settings → Your server

const SOURCE_CHOICES: [string, string[]][] = [
  ["Soulseek, then YouTube", ["soulseek", "youtube"]], ["YouTube, then Soulseek", ["youtube", "soulseek"]],
  ["Only Soulseek", ["soulseek"]], ["Only YouTube", ["youtube"]],
];

export function ServerSettingsSection({ Toggle }: { Toggle: ComponentType<{ on: boolean; onChange: (on: boolean) => void; label: string }> }) {
  const admin = isAdmin();
  const [reload, setReload] = useState(0);
  const status = useAsync(`server:status:${reload}`, syncStatus);
  const settings = useAsync(`server:settings:${reload}`, serverSettings);
  const tick = useTicker(!!status.data?.running, 5000);
  useEffect(() => { if (tick) { invalidate("server:"); setReload((n) => n + 1); } }, [tick]);
  const st = status.data;
  const v = settings.data;
  const save = async (change: Parameters<typeof putServerSettings>[0], msg: string) => {
    try { await putServerSettings(change); notices.set(msg); invalidate("server:"); setReload((n) => n + 1); } catch (e) { fail(e); }
  };
  const start = async (fn: () => Promise<{ started: boolean; reason?: string | null }>, ok: string) => {
    try { const r = await fn(); notices.set(r.started ? ok : r.reason || "That's already running"); invalidate("server:"); setReload((n) => n + 1); }
    catch (e) { fail(e); }
  };
  const sourcesKey = v?.songSources.join(",");
  const last = st?.last_run;

  return (
    <section>
      <h2>Your server</h2>
      <div className="set-row">
        <div><div className="set-label">Spotify library sync</div><div className="muted small">
          {!st ? (status.error ? status.error : "Checking…") : !st.connected ? "Not connected to Spotify. Connect it from the server's web page." : <>
            Connected as {st.account?.name || "your Spotify account"}.{" "}
            {st.running ? "Syncing now…" : last?.finished_at ? `Last synced ${relTime(last.finished_at)}${last.status === "failed" ? " (it failed)" : ""}.` : ""}
            {st.next_run && !st.running ? ` Next sync ${relTime(st.next_run)}.` : ""}
          </>}
        </div></div>
        {admin && st?.connected && <button className="create-btn" disabled={st.running} onClick={() => start(syncNow, "Sync started")}>
          <Icon name="refresh" size={16} />{st.running ? "Syncing…" : "Sync now"}</button>}
      </div>
      {v && (
        <div className="set-row">
          <div><div className="set-label">Sync every</div><div className="muted small">How often the server reads your Spotify playlists, likes and saves. Only changed playlists are read again.</div></div>
          <select className="set-select" value={v.syncIntervalHours} disabled={!admin}
            onChange={(e) => save({ syncIntervalHours: Number(e.target.value) }, `Syncing ${intervalLabel(Number(e.target.value)).toLowerCase()}`)}>
            {[...new Set([...SYNC_INTERVALS, v.syncIntervalHours])].sort((a, b) => a - b).map((h) => <option key={h} value={h}>{intervalLabel(h)}</option>)}
          </select>
        </div>
      )}
      <div className="set-row">
        <div><div className="set-label">Match with your library</div><div className="muted small">Checks which Spotify songs are on your server. It runs after every sync and download; run it now after copying music in yourself.</div></div>
        {admin && <button className="create-btn" onClick={() => start(matchNow, "Matching started")}>Match now</button>}
      </div>
      {v && <>
        <div className="set-row">
          <div><div className="set-label">Download missing songs automatically</div><div className="muted small">
            {v.songsAuto ? `On: about ${v.songsPerHour} songs an hour, from ${sourcesLabel(v.songSources)}.` : "Off: songs download only when you ask (Download on a song, album or playlist)."}
          </div></div>
          <Toggle on={v.songsAuto} label="Download missing songs automatically"
            onChange={(on) => { if (admin) void save({ songsAuto: on }, on ? "Missing songs will download automatically" : "Songs download only when you ask now"); }} />
        </div>
        {v.songsAuto && (
          <div className="set-row">
            <div><div className="set-label">Songs per hour</div><div className="muted small">Lower it if your server is slow.</div></div>
            <select className="set-select" value={v.songsPerHour} disabled={!admin} onChange={(e) => save({ songsPerHour: Number(e.target.value) }, `${e.target.value} songs an hour`)}>
              {[...new Set([...PACES, v.songsPerHour])].sort((a, b) => a - b).map((n) => <option key={n} value={n}>{n}</option>)}
            </select>
          </div>
        )}
        <div className="set-row">
          <div><div className="set-label">Where songs come from</div><div className="muted small">When the first source doesn't have a song, Tune tries the next one.</div></div>
          <select className="set-select" value={sourcesKey} disabled={!admin}
            onChange={(e) => { const c = SOURCE_CHOICES.find(([, s]) => s.join(",") === e.target.value); if (c) void save({ songSources: c[1] }, c[0]); }}>
            {SOURCE_CHOICES.filter(([, s]) => s.every((x) => v.songSourcesEnabled.includes(x)) || s.join(",") === sourcesKey)
              .map(([l, s]) => <option key={l} value={s.join(",")}>{l}</option>)}
          </select>
        </div>
        <div className="set-row">
          <div><div className="set-label">Soulseek format</div><div className="muted small">Applies to songs downloaded from now on.</div></div>
          <select className="set-select" value={v.soulseekPrefer} disabled={!admin} onChange={(e) => save({ soulseekPrefer: e.target.value }, `Soulseek: ${e.target.value.toUpperCase()} first`)}>
            <option value="mp3">MP3 (smaller files)</option>
            <option value="flac">FLAC (lossless)</option>
          </select>
        </div>
      </>}
      <StemsRows Toggle={Toggle} admin={admin} />
      <div className="set-row">
        <div><div className="set-label">Server tools</div><div className="muted small">Songs that aren't on your server yet, downloads, and playlist imports.</div></div>
        <div className="st-links">
          <button className="create-btn" onClick={() => nav.go({ name: "missing" })}>Missing music</button>
          <button className="create-btn" onClick={() => nav.go({ name: "downloads" })}>Downloads</button>
          {admin && <button className="create-btn" onClick={() => nav.go({ name: "import" })}>Import playlists</button>}
        </div>
      </div>
      {!admin && <p className="small faint">Only an administrator of your server can change these.</p>}
    </section>
  );
}

// ---------------------------------------------------------------- instrument separation (admin)

const mb = (bytes: number) => bytes >= 1e9 ? `${(bytes / 1e9).toFixed(1)} GB` : `${Math.max(1, Math.round(bytes / 1e6))} MB`;

function StemsRows({ Toggle, admin }: { Toggle: ComponentType<{ on: boolean; onChange: (on: boolean) => void; label: string }>; admin: boolean }) {
  const [reload, setReload] = useState(0);
  const status = useAsync(`stems:status:${reload}`, stemsApi.status);
  const cache = useAsync(`stems:cache:${reload}`, () => admin ? stemsApi.cache() : Promise.resolve(null));
  const [showCache, setShowCache] = useState(false);
  const st = status.data;
  if (status.error) return null;          // a server without the mixer
  const w = st?.worker;
  const refresh = () => { invalidate("stems:"); setReload((n) => n + 1); };
  const workerLine = !st ? "Checking…" : !w?.online ? "The separation worker isn't running on the server (compose profile \"stems\")."
    : w.blocked ? w.blocked
    : [`Worker running: ${w.model ?? "htdemucs_6s"}, ${w.threads ?? 2} threads`,
       w.memLimitMb ? `memory cap ${w.memLimitMb} MB` : null,
       w.peakMb ? `last split used ${w.peakMb} MB` : null,
       w.secondsPerMinute ? `about ${Math.round(w.secondsPerMinute / 6) / 10} min per minute of music` : null].filter(Boolean).join(", ") + "."
      + (st.processing ? " Splitting a song now." : "") + (st.queued ? ` ${st.queued} waiting.` : "");
  return (
    <>
      <div className="set-row">
        <div><div className="set-label">Instrument separation</div><div className="muted small">
          Splits songs into {stemList(st?.stems ?? STEMS)} for the mixer, on your server only (no cloud){w?.model?.startsWith("dsp") ? ", with signal processing (no AI)" : ""}. {workerLine}
          {w?.online && st?.enabled && w.waiting ? ` ${w.waiting}` : ""}
        </div></div>
        {st && <Toggle on={st.enabled} label="Instrument separation" onChange={async (on) => {
          if (!admin) return;
          try { await stemsApi.setEnabled(on); notices.set(on ? "Instrument separation is on" : "Instrument separation is off"); refresh(); } catch (e) { fail(e); }
        }} />}
      </div>
      {admin && cache.data && (
        <div className="set-row">
          <div><div className="set-label">Stems kept on the server</div><div className="muted small">
            {cache.data.sets.length ? `${cache.data.sets.length} song${cache.data.sets.length === 1 ? "" : "s"}, ${mb(cache.data.bytes)}` : "None yet"}
            {cache.data.diskFree != null ? `. ${mb(cache.data.diskFree)} free on that disk.` : "."}
          </div></div>
          {cache.data.sets.length > 0 && <button className="create-btn" onClick={() => setShowCache(!showCache)}>{showCache ? "Hide" : "Manage"}</button>}
        </div>
      )}
      {admin && showCache && cache.data?.sets.map((x) => (
        <div key={x.hash} className="set-row st-cache-row">
          <div className="small"><div className="ellipsis">{x.title ?? x.songs[0] ?? x.hash.slice(0, 12)}</div>
            <div className="muted">{[x.artist, mb(x.bytes), `used ${relTime(x.usedAt)}`].filter(Boolean).join(" · ")}</div></div>
          <button className="create-btn" onClick={async () => {
            try { await stemsApi.deleteCache(x.hash); notices.set("Stems deleted"); refresh(); } catch (e) { fail(e); }
          }}><Icon name="trash" size={16} />Delete</button>
        </div>
      ))}
    </>
  );
}
