// Pages for what's on your own server: What's New, Browse all, genres, albums, Tune playlists, Recently played, lyrics;
// and Settings.
import { ServerSettingsSection } from "./ServerTools";
import { kept, refreshKept, removeAll, saved, totalBytes } from "./offline";
import { useEffect, useMemo, useRef, useState } from "react";
import { coverUrl, getSession, sync, type Song, type SpTrack } from "./api";
import { controls, notices, view } from "./connect";
import { Icon } from "./icons";
import { libraryItemMenu, listMenu, showMenu, type MenuItem } from "./menu";
import { Card, Cover, DownloadButton, Failed, KeptPage, Loading, PlayFab, TrackTable, useTrackView } from "./pages";
import { played, privateSession } from "./player";
import { CROSSFADE_MAX, EQ_BANDS, EQ_MAX_DB, EQ_PRESETS, eq, playback, presetOf, QUALITIES, quality } from "./settings";
import { openDialog } from "./dialogs";
import { bumpPlaylists, playlistsVersion, releaseType, server, toSong, trackOf, type SAlbum } from "./server";
import { canEdit, duplicate, extras, isCollaborative, isOwner, layout, playlistCover, removeSongs, setCollaborative, setPublic } from "./playlists";
import { Store, useStore } from "./store";
import { ago, formatTime, formatTotal, headerColor, invalidate, nav, useAsync } from "./util";

/** Spotify's bright Browse colours. */
const TILE_COLORS = ["#dc148c", "#006450", "#1e3264", "#8400e7", "#e8115b", "#477d95", "#ba5d07", "#148a08", "#503750", "#e13300", "#7358ff", "#27856a", "#8d67ab", "#af2896", "#509bf5", "#0d73ec"];
export function tileColor(name: string) {
  let h = 0;
  for (const c of name) h = (h * 31 + c.charCodeAt(0)) | 0;
  return TILE_COLORS[Math.abs(h) % TILE_COLORS.length];
}

async function playAlbum(a: { id: string; name: string }, shuffle = false) {
  const full = await server.album(a.id);
  const songs = (full.song ?? []).map(toSong);
  if (songs.length) controls.play(songs, 0, { shuffle, contextName: full.name, contextId: `srv:album:${a.id}` });
}

/** A Song (e.g. from Recently played) in the track list's shape. */
export const songTrack = (s: Song): SpTrack => ({
  spotifyId: `local:${s.id}`, title: s.title, artists: s.artist ? [s.artist] : [], album: s.album,
  durationMs: s.duration ? s.duration * 1000 : undefined, image: s.image || coverUrl(s.coverArt, 120), playable: true,
  local: { id: s.id, title: s.title, artist: s.artist, album: s.album, albumId: s.albumId, artistId: s.artistId, coverArt: s.coverArt, duration: s.duration },
});

// ---------------------------------------------------------------- What's New (the bell)

const SEEN_KEY = "tune.newSeen";
/** The newest "added" time you've seen on What's New; the bell shows a dot for anything newer. */
export const newSeen = new Store<number>(Number(localStorage.getItem(SEEN_KEY) || 0));
export const newestAdded = (albums: SAlbum[] | undefined) => Math.max(0, ...(albums ?? []).map((a) => Date.parse(a.created ?? "") || 0));

export function WhatsNewPage() {
  const res = useAsync("new", () => server.newest(40));
  const [kind, setKind] = useState<"Album" | "Single" | null>(null);
  const [saved, setSaved] = useState<Set<string>>(new Set());
  const v = useStore(view);
  useEffect(() => {
    const t = newestAdded(res.data);
    if (t > newSeen.get()) { newSeen.set(t); localStorage.setItem(SEEN_KEY, String(t)); }
    setSaved(new Set((res.data ?? []).filter((a) => a.starred).map((a) => a.id)));
  }, [res.data]);
  if (!res.data) return res.error ? <Failed message={res.error} /> : <Loading />;
  const albums = res.data.filter((a) => !kind || releaseType(a) === kind);
  async function save(a: SAlbum) {
    const on = !saved.has(a.id);
    const next = new Set(saved); if (on) next.add(a.id); else next.delete(a.id);
    setSaved(next);
    try { await server.starAlbum(a.id, on); notices.set(on ? "Saved to Your Library" : "Removed from Your Library"); }
    catch { notices.set("Couldn't save the album"); }
  }
  return (
    <div className="page whatsnew">
      <h1 className="page-title">What's New</h1>
      <p className="muted page-lead">The latest releases added to your server.</p>
      <div className="pills">
        {(["Album", "Single"] as const).map((k) => (
          <button key={k} className={"pill" + (kind === k ? " on" : "")} onClick={() => setKind(kind === k ? null : k)}>{k === "Album" ? "Albums" : "Singles"}</button>
        ))}
      </div>
      <h2 className="sub-h new-h">New</h2>
      {albums.length === 0 && <p className="muted">Nothing new yet.</p>}
      {albums.map((a) => {
        const ctx = `srv:album:${a.id}`;
        const playingHere = v.contextId === ctx;
        return (
          <div key={a.id} className="new-row" onContextMenu={(e) => {
            e.preventDefault();
            const at = { clientX: e.clientX, clientY: e.clientY, preventDefault() {}, stopPropagation() {} };
            server.album(a.id).then((full) => showMenu(at, listMenu((full.song ?? []).map(toSong)))).catch(() => {});
          }}>
            <div className="new-art" onClick={() => nav.go({ name: "salbum", id: a.id })}><Cover src={coverUrl(a.coverArt, 300)} size={124} /></div>
            <div className="new-text">
              <a className="new-title" onClick={() => nav.go({ name: "salbum", id: a.id })}>{a.name}</a>
              <span className="new-artist">{a.artist}</span>
              <span className="new-meta">{releaseType(a)} <span className="dotsep">•</span> {ago(a.created)}</span>
              <div className="new-actions">
                <button className={"icon-btn" + (saved.has(a.id) ? " accent" : "")} onClick={() => save(a)}
                  title={saved.has(a.id) ? "Remove from Your Library" : "Save to Your Library"}>
                  <Icon name={saved.has(a.id) ? "check" : "addCircle"} size={24} />
                </button>
                <button className="play-white" aria-label={playingHere && v.isPlaying ? "Pause" : "Play"}
                  onClick={() => playingHere ? controls.togglePlay() : playAlbum(a)}>
                  <Icon name={playingHere && v.isPlaying ? "pause" : "play"} size={20} />
                </button>
              </div>
            </div>
          </div>
        );
      })}
    </div>
  );
}

// ---------------------------------------------------------------- Browse all

export function BrowsePage() {
  const res = useAsync("genres", server.genres);
  return (
    <div className="page browse">
      <h1 className="sub-h browse-h">Browse all</h1>
      <div className="tiles">
        <div className="tile" style={{ background: "#8400e7" }} onClick={() => nav.go({ name: "new" })}>
          <span>New releases</span><div className="tile-art icon-art"><Icon name="bell" size={56} /></div>
        </div>
        <div className="tile" style={{ background: "#477d95" }} onClick={() => nav.go({ name: "recents" })}>
          <span>Recently played</span><div className="tile-art icon-art"><Icon name="clock" size={56} /></div>
        </div>
        {(res.data ?? []).slice(0, 60).map((g) => <GenreTile key={g.value} genre={g.value} />)}
      </div>
      {!res.data && (res.error ? <Failed message={res.error} /> : <Loading />)}
    </div>
  );
}

function GenreTile({ genre }: { genre: string }) {
  const cover = useAsync(`genreCover:${genre}`, async () => (await server.genreAlbums(genre, 1))[0]?.coverArt ?? null);
  return (
    <div className="tile" style={{ background: tileColor(genre) }} onClick={() => nav.go({ name: "genre", id: genre })}>
      <span>{genre}</span>
      {cover.data && <img className="tile-art" src={coverUrl(cover.data, 200)} alt="" draggable={false} />}
    </div>
  );
}

export function GenrePage({ genre }: { genre: string }) {
  const res = useAsync(`genre:${genre}`, async () => {
    const [albums, songs] = await Promise.all([server.genreAlbums(genre), server.genreSongs(genre, 30).catch(() => [])]);
    return { albums, raw: songs, songs: songs.map(trackOf) };
  });
  const [more, setMore] = useState(false);
  const color = tileColor(genre);
  const d = res.data;
  return (
    <div className="page collection genre" style={{ ["--hdr" as string]: color }}>
      <header className="genre-hero"><h1>{genre}</h1></header>
      {!d ? (res.error ? <Failed message={res.error} /> : <Loading />) : <>
        {d.songs.length > 0 && <>
          <div className="actions">
            <PlayFab big onClick={() => controls.play(d.raw.map(toSong), 0, { shuffle: true, contextName: genre, contextId: `srv:genre:${genre}` })} />
          </div>
          <h2 className="sub-h">Songs</h2>
          <TrackTable tracks={more ? d.songs : d.songs.slice(0, 5)} ctx={{ name: genre, id: `srv:genre:${genre}` }} />
          {d.songs.length > 5 && <button className="link-btn" onClick={() => setMore(!more)}>{more ? "Show less" : "See more"}</button>}
        </>}
        {d.albums.length > 0 && <section className="section">
          <h2>Albums</h2>
          <div className="grid">
            {d.albums.map((a) => <Card key={a.id} title={a.name} subtitle={[a.year, a.artist].filter(Boolean).join(" • ")} image={coverUrl(a.coverArt, 300)}
              onOpen={() => nav.go({ name: "salbum", id: a.id })} onPlay={() => playAlbum(a)} />)}
          </div>
        </section>}
      </>}
    </div>
  );
}

// ---------------------------------------------------------------- an album on your server

export function ServerAlbumPage({ id }: { id: string }) {
  const res = useAsync(`salbum:${id}`, () => server.album(id));
  const v = useStore(view);
  const [saved, setSaved] = useState<boolean | null>(null);
  const a = res.data;
  const tracks = useMemo(() => (a?.song ?? []).map(trackOf), [a]);
  if (!a) return res.error ? <Failed message={res.error} /> : <Loading />;
  const ctx = { name: a.name, id: `srv:album:${a.id}` };
  const playingHere = v.contextId === ctx.id;
  const isSaved = saved ?? !!a.starred;
  const total = (a.song ?? []).reduce((s, x) => s + (x.duration ?? 0), 0) * 1000;
  return (
    <div className="page collection" style={{ ["--hdr" as string]: headerColor(a.id) }}>
      <header className="hero">
        <Cover src={coverUrl(a.coverArt, 500)} size={232} />
        <div className="hero-text">
          <span className="kind">{releaseType(a)}</span>
          <h1 className={a.name.length > 28 ? "long" : ""}>{a.name}</h1>
          <span className="meta"><b>{a.artist}</b>{a.year ? ` • ${a.year}` : ""} • {(a.song ?? []).length} songs, {formatTotal(total)}</span>
        </div>
      </header>
      <div className="actions">
        <PlayFab big playing={playingHere && v.isPlaying} onClick={() => playingHere ? controls.togglePlay() : playAlbum(a)} />
        <button className={"icon-btn" + (isSaved ? " accent" : "")} title={isSaved ? "Remove from Your Library" : "Save to Your Library"}
          onClick={async () => { setSaved(!isSaved); try { await server.starAlbum(a.id, !isSaved); invalidate("new"); } catch { setSaved(isSaved); } }}>
          <Icon name={isSaved ? "check" : "addCircle"} size={32} />
        </button>
        <button className="icon-btn" title="More options" onClick={(e) => showMenu(e, listMenu((a.song ?? []).map(toSong)))}><Icon name="more" size={32} /></button>
      </div>
      <TrackTable tracks={tracks} ctx={ctx} showAlbum={false} showCover={false} />
      {a.created && <p className="muted small album-foot">Added {ago(a.created)}</p>}
    </div>
  );
}

// ---------------------------------------------------------------- a playlist made in Tune

export function ServerPlaylistPage({ id }: { id: string }) {
  const [reload, setReload] = useState(0);
  const pv = useStore(playlistsVersion);
  const res = useAsync(`splaylist:${id}`, () => server.playlist(id), reload + pv * 1000);
  const v = useStore(view);
  useStore(extras);
  useStore(layout);
  const p = res.data;
  const keptHere = useStore(kept)[`srv:playlist:${id}`];
  const tracks = useMemo(() => (p?.entry ?? []).map(trackOf), [p]);
  useEffect(() => { if (p && keptHere) refreshKept(`srv:playlist:${id}`, tracks); }, [tracks, id, !!keptHere]);
  const tv = useTrackView(tracks);
  if (!p) return res.error ? (keptHere ? <KeptPage k={keptHere} /> : <Failed message={res.error} />) : <Loading />;
  const ctx = { name: p.name, id: `srv:playlist:${p.id}` };
  const playingHere = v.contextId === ctx.id;
  const songs = (p.entry ?? []).map(toSong);
  const mine = isOwner(p);
  const editable = canEdit(p);
  const collab = isCollaborative(p);
  const refresh = () => { invalidate(`splaylist:${id}`); bumpPlaylists(); setReload((n) => n + 1); };
  const edit = () => mine && openDialog({ kind: "editPlaylist", playlist: p });
  const act = (f: () => Promise<unknown>, done: string, failed: string) => async () => {
    try { await f(); notices.set(done); refresh(); } catch (e) { notices.set((e as Error).message || failed); }
  };
  const removeRows = async (rows: number[]) => {
    const list = rows.map((r) => tv.index[r]).map((i) => ({ index: i, id: (p.entry ?? [])[i].id }));
    try { await removeSongs(p, list); refresh(); notices.set(list.length === 1 ? `Removed from ${p.name}` : `Removed ${list.length} songs from ${p.name}`); }
    catch (e) { notices.set((e as Error).message || "Couldn't remove the songs"); }
  };
  const more: MenuItem[] = [];
  if (mine) more.push(
    { label: "Edit details", icon: "edit", onClick: edit },
    { label: p.public ? "Make private" : "Make public", icon: p.public ? "lock" : "globe", onClick: act(() => setPublic(p, !p.public), p.public ? "Only you can see this playlist now" : "Other Tune users can see this playlist now", "Couldn't change who can see it") },
    { label: collab ? "Make non-collaborative" : "Make collaborative", icon: "people", onClick: act(() => setCollaborative(p, !collab), collab ? "Only you can change this playlist now" : "Other Tune users can now add and remove songs", "Couldn't change the playlist") },
  );
  more.push({ label: mine ? "Duplicate" : "Save a copy", icon: "copy", onClick: async () => {
    try { const nid = await duplicate(p); if (nid) { notices.set("Playlist duplicated"); nav.go({ name: "splaylist", id: nid }); } else notices.set("Couldn't duplicate the playlist"); }
    catch { notices.set("Couldn't duplicate the playlist"); }
  } });
  more.push({ label: "", divider: true }, ...libraryItemMenu(ctx.id));
  if (mine) more.push({ label: "", divider: true }, { label: "Delete", icon: "trash", danger: true, onClick: async () => {
    if (!confirm(`Delete "${p.name}"? This removes it from your server.`)) return;
    try { await server.deletePlaylist(id); bumpPlaylists(); nav.go({ name: "home" }); notices.set("Removed from Your Library"); }
    catch { notices.set("Couldn't delete the playlist"); }
  } });
  return (
    <div className="page collection" style={{ ["--hdr" as string]: headerColor(p.id) }}>
      <header className="hero">
        <div className={"hero-art" + (mine ? " editable" : "")} onClick={edit} title={mine ? "Choose photo" : undefined}>
          <Cover src={playlistCover(p, 500)} size={232} />
          {mine && <span className="edit-art-hover"><Icon name="edit" size={44} /><span>Choose photo</span></span>}
        </div>
        <div className="hero-text">
          <span className="kind">{p.public ? "Public Playlist" : "Private Playlist"}</span>
          <h1 className={(p.name.length > 28 ? "long" : "") + (mine ? " clickable" : "")} onClick={edit} title={mine ? "Edit details" : undefined}>{p.name}</h1>
          {p.comment && p.comment !== "Imported from Spotify by Tune" && <p className="hero-desc">{p.comment}</p>}
          <span className="meta"><b>{p.owner ?? getSession()?.username}</b>{collab && <> • <Icon name="people" size={14} /> Collaborative</>}
            {songs.length > 0 && ` • ${songs.length} songs, ${formatTotal((p.duration ?? 0) * 1000)}`}</span>
        </div>
      </header>
      <div className="actions">
        {songs.length > 0 && <PlayFab big playing={playingHere && v.isPlaying}
          onClick={() => playingHere ? controls.togglePlay() : controls.play(songs, 0, { contextName: p.name, contextId: ctx.id })} />}
        <DownloadButton listKey={ctx.id} name={p.name} kind="Playlist" tracks={tracks} image={playlistCover(p, 500)} />
        <button className="icon-btn" title="More options" onClick={(e) => showMenu(e, songs.length ? listMenu(songs, [{ label: "", divider: true }, ...more]) : more)}><Icon name="more" size={32} /></button>
        {songs.length > 0 && tv.tools}
      </div>
      {songs.length > 0
        ? <TrackTable tracks={tv.shown} ctx={ctx} numbers={tv.ordered ? undefined : tv.index}
            onRemove={editable ? (i) => removeRows([i]) : undefined}
            onRemoveMany={editable ? removeRows : undefined}
            onMove={mine && tv.ordered ? async (from, to) => {
              const ids = (p.entry ?? []).map((s) => s.id);
              const [moved] = ids.splice(from, 1);
              ids.splice(to, 0, moved);
              try { await server.setPlaylistSongs(id, ids); refresh(); } catch { notices.set("Couldn't save the new order"); }
            } : undefined} />
        : <div className="empty-list">
            <h2>Let's find something for your playlist</h2>
            <p className="muted">Right-click any song and choose <b>Add to playlist</b>.</p>
            <button className="pill on" onClick={() => nav.go({ name: "search", q: "" })}>Search for songs</button>
          </div>}
      {tv.filtering && tv.shown.length === 0 && <p className="muted pad-24">No songs match your search.</p>}
    </div>
  );
}

// ---------------------------------------------------------------- Recently played

export function RecentsPage() {
  const list = useStore(played);
  const tracks = useMemo(() => list.map((p) => songTrack(p.song)), [list]);
  return (
    <div className="page collection" style={{ ["--hdr" as string]: "#477d95" }}>
      <header className="hero">
        <div className="cover recents-cover" style={{ width: 232, height: 232 }}><Icon name="clock" size={96} /></div>
        <div className="hero-text">
          <span className="kind">Playlist</span>
          <h1>Recently played</h1>
          <span className="meta">On this computer • {list.length} songs</span>
        </div>
      </header>
      {tracks.length
        ? <TrackTable tracks={tracks} ctx={{ name: "Recently played", id: "srv:recents" }} />
        : <div className="empty-list"><p className="muted">Songs you play here show up here.</p></div>}
    </div>
  );
}

// ---------------------------------------------------------------- lyrics

export function LyricsPage() {
  const v = useStore(view);
  const song = v.song;
  const res = useAsync(song ? `lyrics:${song.id}` : null, () => server.lyrics(song!.id));
  const box = useRef<HTMLDivElement>(null);
  const lines = res.data?.line ?? [];
  const synced = !!res.data?.synced;
  const active = synced ? lines.reduce((at, l, i) => ((l.start ?? Infinity) <= v.positionMs ? i : at), -1) : -1;
  useEffect(() => {
    const el = box.current?.querySelector(`[data-i="${active}"]`) as HTMLElement | null;
    el?.scrollIntoView({ block: "center", behavior: "smooth" });
  }, [active]);
  const color = headerColor(song?.albumId || song?.id || "lyrics");
  if (!song) return <div className="center-fill muted"><Icon name="mic" size={64} /><p>Play a song to see its lyrics.</p></div>;
  return (
    <div className="page lyrics" style={{ background: color }} ref={box}>
      {!res.data && !res.error && res.loading && <Loading />}
      {res.data?.instrumental && <div className="center-fill"><h2>This song is instrumental. Enjoy the music.</h2></div>}
      {(res.data === null || (res.data && !lines.length && !res.data.instrumental) || res.error) && (
        <div className="center-fill"><h2>Looks like we don't have the lyrics for this song.</h2></div>
      )}
      {lines.map((l, i) => (
        <p key={i} data-i={i} className={"lyric" + (!synced ? " plain" : i < active ? " past" : i === active ? " now" : "")}
          onClick={() => synced && l.start != null && controls.seek(l.start)}>
          {l.value || "♪"}
        </p>
      ))}
      {lines.length > 0 && <p className="muted small lyric-foot">{synced ? `Synced lyrics • ${formatTime(v.positionMs)}` : "Lyrics"}
        {res.data?.source === "lrclib" && " • Lyrics provided by LRCLIB"}</p>}
    </div>
  );
}

// ---------------------------------------------------------------- settings

const bandLabel = (hz: number) => (hz >= 1000 ? `${hz / 1000}kHz` : `${hz}Hz`);

export function SettingsPage() {
  const q = useStore(quality);
  const e = useStore(eq);
  const priv = useStore(privateSession);
  const pb = useStore(playback);
  const sv = useStore(saved);
  const kp = useStore(kept);
  const measured = useAsync<{ total: number; measured: number }>("loudness-summary", () => sync("library/loudness/summary"));
  const preset = presetOf(e.gains);
  const setGain = (i: number, db: number) => eq.set({ ...e, gains: e.gains.map((g, j) => (j === i ? db : g)) });
  return (
    <div className="page settings">
      <h1 className="page-title">Settings</h1>

      <section>
        <h2>Audio quality</h2>
        <div className="set-row">
          <div><div className="set-label">Streaming quality</div><div className="muted small">Lower quality uses less of your connection. Navidrome converts the song on the fly.</div></div>
          <select className="set-select" value={q.kbps} onChange={(ev) => quality.set({ kbps: Number(ev.target.value) })}>
            {QUALITIES.map((o) => <option key={o.kbps} value={o.kbps}>{o.label}: {o.note}</option>)}
          </select>
        </div>
        <div className="set-row">
          <div><div className="set-label">Equalizer</div><div className="muted small">Adjust the sound for the songs played on this computer.</div></div>
          <Toggle on={e.on} onChange={(on) => eq.set({ ...e, on })} label="Equalizer" />
        </div>
        <div className={"eq-box" + (e.on ? "" : " off")}>
          <div className="eq-top">
            <select className="set-select" value={preset ?? ""} disabled={!e.on}
              onChange={(ev) => ev.target.value && eq.set({ ...e, gains: [...EQ_PRESETS[ev.target.value]] })}>
              {!preset && <option value="">Manual</option>}
              {Object.keys(EQ_PRESETS).map((n) => <option key={n} value={n}>{n}</option>)}
            </select>
            <button className="link-btn small" disabled={!e.on || preset === "Flat"} onClick={() => eq.set({ ...e, gains: [...EQ_PRESETS.Flat] })}>Reset</button>
          </div>
          <div className="eq-bands">
            {EQ_BANDS.map((hz, i) => (
              <label key={hz} className="eq-band">
                <span className="small muted">{e.gains[i] > 0 ? "+" : ""}{e.gains[i]} dB</span>
                <input type="range" min={-EQ_MAX_DB} max={EQ_MAX_DB} step={1} value={e.gains[i]} disabled={!e.on}
                  onChange={(ev) => setGain(i, Number(ev.target.value))} aria-label={`${bandLabel(hz)} gain`} />
                <span className="small">{bandLabel(hz)}</span>
              </label>
            ))}
          </div>
        </div>
      </section>

      <section>
        <h2>Playback</h2>
        <div className="set-row">
          <div><div className="set-label">Crossfade songs</div><div className="muted small">Fade the end of one song into the start of the next.</div></div>
          <Toggle on={pb.crossfade > 0} onChange={(on) => playback.set({ ...pb, crossfade: on ? 5 : 0 })} label="Crossfade songs" />
        </div>
        {pb.crossfade > 0 && (
          <div className="set-row set-slider">
            <span className="small muted">1 s</span>
            <input type="range" min={1} max={CROSSFADE_MAX} step={1} value={pb.crossfade}
              onChange={(ev) => playback.set({ ...pb, crossfade: Number(ev.target.value) })} aria-label="Crossfade length" />
            <span className="small">{pb.crossfade} s</span>
          </div>
        )}
        <div className="set-row">
          <div><div className="set-label">Autoplay</div><div className="muted small">When your music ends, keep playing similar songs.</div></div>
          <Toggle on={pb.autoplay} onChange={(on) => playback.set({ ...pb, autoplay: on })} label="Autoplay" />
        </div>
        <div className="set-row">
          <div><div className="set-label">Normalize volume</div><div className="muted small">
            Set the same volume level for all songs.
            {measured.data && measured.data.measured < measured.data.total && ` The server has measured ${measured.data.measured.toLocaleString()} of ${measured.data.total.toLocaleString()} songs so far.`}
          </div></div>
          <Toggle on={pb.normalize} onChange={(on) => playback.set({ ...pb, normalize: on })} label="Normalize volume" />
        </div>
      </section>

      <ServerSettingsSection Toggle={Toggle} />

      <section>
        <h2>Storage</h2>
        <div className="set-row">
          <div><div className="set-label">Downloads</div><div className="muted small">
            {sv.size ? `${sv.size} songs, ${(totalBytes(sv) / 1048576).toFixed(0)} MB on this computer, in ${Object.keys(kp).length} downloaded list${Object.keys(kp).length === 1 ? "" : "s"}.` : "Nothing downloaded yet. Use the download button on a playlist or album."}
          </div></div>
          <button className="create-btn" disabled={!Object.keys(kp).length && !sv.size}
            onClick={async () => { await removeAll(); notices.set("Removed all downloads"); }}>Remove all downloads</button>
        </div>
      </section>

      <section>
        <h2>Social</h2>
        <div className="set-row">
          <div><div className="set-label">Private session</div><div className="muted small">Nothing you play is recorded in Recently played or your play counts.</div></div>
          <Toggle on={priv} onChange={(on) => privateSession.set(on)} label="Private session" />
        </div>
      </section>

      <section>
        <h2>Keyboard</h2>
        <div className="set-row">
          <div><div className="set-label">Keyboard shortcuts</div><div className="muted small">Ctrl + / shows them at any time.</div></div>
          <button className="create-btn" onClick={() => openDialog({ kind: "shortcuts" })}>Show</button>
        </div>
      </section>

      <section>
        <h2>About</h2>
        <div className="set-row"><div><div className="set-label">Server</div><div className="muted small">{getSession()?.server}</div></div></div>
      </section>
    </div>
  );
}

function Toggle({ on, onChange, label }: { on: boolean; onChange: (on: boolean) => void; label: string }) {
  return <button role="switch" aria-checked={on} aria-label={label} className={"toggle" + (on ? " on" : "")} onClick={() => onChange(!on)}><i /></button>;
}
