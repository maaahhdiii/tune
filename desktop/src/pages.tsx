import { useEffect, useMemo, useRef, useState, type DragEvent, type KeyboardEvent, type MouseEvent, type ReactNode } from "react";
import { MadeForYou } from "./discover";
import { keep, kept, offlineAvailable, progressOf, refreshKept, saved, unkeep, type Kept } from "./offline";
import { hidden, setFollowed } from "./follows";
import { artOf, canDownload, getSession, isAdmin, library, songOf, type SearchResult, type Song, type SpAlbum, type SpArtist, type SpPlaylist, type SpTrack } from "./api";
import { controls, notices, view } from "./connect";
import { Icon } from "./icons";
import { likes, toggleLike } from "./likes";
import { libraryItemMenu, listMenu, showMenu, songMenu, type MenuItem } from "./menu";
import { BrowsePage } from "./pages2";
import { bumpPlaylists } from "./server";
import { useStore } from "./store";
import { formatTime, formatTotal, headerColor, invalidate, libraryKey, nav, useAsync, type Route } from "./util";

// ---------------------------------------------------------------- pieces

export function Cover({ src, round, size, icon = "music" }: { src?: string; round?: boolean; size?: number; icon?: "music" | "person" | "folder" }) {
  const [broken, setBroken] = useState(false);
  const style = size ? { width: size, height: size } : undefined;
  return (
    <div className={"cover" + (round ? " round" : "")} style={style}>
      {src && !broken ? <img src={src} alt="" loading="lazy" draggable={false} onError={() => setBroken(true)} />
        : <Icon name={icon} size={size ? Math.max(16, size / 3) : 40} />}
    </div>
  );
}

export function LikedCover({ size }: { size?: number }) {
  return <div className="cover liked-cover" style={size ? { width: size, height: size } : undefined}><Icon name="heart" size={size ? size * 0.4 : 64} /></div>;
}

export function PlayFab({ onClick, playing, big }: { onClick: () => void; playing?: boolean; big?: boolean }) {
  return (
    <button className={"fab" + (big ? " big" : "")} onClick={(e) => { e.stopPropagation(); onClick(); }} aria-label={playing ? "Pause" : "Play"}>
      <Icon name={playing ? "pause" : "play"} size={big ? 28 : 24} />
    </button>
  );
}

export function Card({ title, subtitle, image, round, onOpen, onPlay, icon, onContextMenu }: { title: string; subtitle?: string; image?: string; round?: boolean; onOpen: () => void; onPlay?: () => void; icon?: "music" | "person" | "folder"; onContextMenu?: (e: MouseEvent) => void }) {
  return (
    <div className="card" onClick={onOpen} onContextMenu={onContextMenu}>
      <div className="card-art">
        <Cover src={image} round={round} icon={icon ?? (round ? "person" : "music")} />
        {onPlay && <PlayFab onClick={onPlay} />}
      </div>
      <div className="card-title">{title}</div>
      {subtitle && <div className="card-sub">{subtitle}</div>}
    </div>
  );
}

export function Section({ title, children }: { title: string; children: ReactNode }) {
  return (
    <section className="section">
      <h2>{title}</h2>
      <div className="shelf">{children}</div>
    </section>
  );
}

export function Loading() { return <div className="center-fill"><div className="spinner" /></div>; }
export function Failed({ message }: { message: string }) {
  return <div className="center-fill muted"><p>{message}</p></div>;
}

/** Plays a list of Spotify tracks from [t] (only the ones on your server). */
export function playTracks(tracks: SpTrack[], from: SpTrack | null, ctx: { name: string; id: string }, shuffle = false) {
  const playable = tracks.map((t) => [t, songOf(t)] as const).filter((p): p is readonly [SpTrack, Song] => !!p[1]);
  if (!playable.length) return;
  const start = from ? Math.max(0, playable.findIndex(([t]) => t.spotifyId === from.spotifyId)) : 0;
  controls.play(playable.map(([, s]) => s), start, { shuffle, contextName: ctx.name, contextId: ctx.id });
}

// ---------------------------------------------------------------- Home

export function HomePage() {
  const home = useAsync("home", library.home);
  const [filter, setFilter] = useState<"all" | "music" | "playlists">("all");
  const v = useStore(view);
  if (!home.data) return home.error ? <Failed message={home.error} /> : <Loading />;
  const h = home.data;
  const quick: { key: string; title: string; image?: string; liked?: boolean; ctx: string; open: () => void; play: () => void }[] = [];
  if (h.liked.total > 0) quick.push({ key: "liked", title: "Liked Songs", liked: true, ctx: "sp:liked:me", open: () => nav.go({ name: "liked" }),
    play: () => library.liked().then((l) => playTracks(l.items, null, { name: "Liked Songs", id: "sp:liked:me" })) });
  h.playlists.slice(0, 7).forEach((p) => quick.push({ key: p.spotifyId, title: p.name, image: p.image, ctx: `sp:playlist:${p.spotifyId}`,
    open: () => nav.go({ name: "playlist", id: p.spotifyId }),
    play: () => library.playlist(p.spotifyId).then((d) => playTracks(d.tracks ?? [], null, { name: p.name, id: `sp:playlist:${p.spotifyId}` })) }));

  return (
    <div className="page home">
      <div className="pills">
        {(["all", "music", "playlists"] as const).map((f) => (
          <button key={f} className={"pill" + (filter === f ? " on" : "")} onClick={() => setFilter(f)}>
            {f === "all" ? "All" : f === "music" ? "Music" : "Playlists"}
          </button>
        ))}
      </div>
      <div className="quick">
        {quick.map((q) => (
          <div key={q.key} className="quick-tile" onClick={q.open}>
            {q.liked ? <LikedCover size={64} /> : <Cover src={q.image} size={64} />}
            <span className={v.contextId === q.ctx ? "accent" : ""}>{q.title}</span>
            <PlayFab onClick={q.play} playing={v.contextId === q.ctx && v.isPlaying} />
          </div>
        ))}
      </div>
      {filter !== "music" && h.playlists.length > 0 && (
        <Section title="Your playlists">
          {h.playlists.map((p) => <PlaylistCard key={p.spotifyId} p={p} />)}
        </Section>
      )}
      {filter !== "playlists" && h.recentlyPlayed.length > 0 && (
        <Section title="Recently played">
          {h.recentlyPlayed.map((t) => (
            <Card key={t.spotifyId} title={t.title} subtitle={t.artists.join(", ")} image={t.image}
              onOpen={() => t.spotifyAlbumId && nav.go({ name: "album", id: t.spotifyAlbumId })}
              onPlay={songOf(t) ? () => controls.play([songOf(t)!], 0) : undefined} />
          ))}
        </Section>
      )}
      {filter !== "music" && <MadeForYou />}
      {filter !== "playlists" && h.albums.length > 0 && (
        <Section title="Your albums">{h.albums.map((a) => <AlbumCard key={a.spotifyId} a={a} />)}</Section>
      )}
      {filter !== "playlists" && h.artists.length > 0 && (
        <Section title="Your artists">{h.artists.map((a) => <ArtistCard key={a.spotifyId} a={a} />)}</Section>
      )}
    </div>
  );
}

function PlaylistCard({ p }: { p: SpPlaylist }) {
  const by = p.owner ? `By ${p.owner}` : "Playlist";
  return <Card title={p.name} subtitle={p.source === "catalog" ? by : p.description || by} image={p.image}
    onOpen={() => nav.go({ name: "playlist", id: p.spotifyId })}
    onPlay={() => library.playlist(p.spotifyId).then((d) => playTracks(d.tracks ?? [], null, { name: p.name, id: `sp:playlist:${p.spotifyId}` }))} />;
}
function AlbumCard({ a }: { a: SpAlbum }) {
  return <Card title={a.name} subtitle={[a.year, a.artists.join(", ")].filter(Boolean).join(" • ")} image={a.image}
    onOpen={() => nav.go({ name: "album", id: a.spotifyId })}
    onPlay={() => library.album(a.spotifyId).then((d) => playTracks(d.tracks ?? [], null, { name: a.name, id: `sp:album:${a.spotifyId}` }))} />;
}
function ArtistCard({ a }: { a: SpArtist }) {
  return <Card title={a.name} subtitle="Artist" image={a.image} round onOpen={() => nav.go({ name: "artist", id: a.spotifyId })} />;
}

// ---------------------------------------------------------------- track list

/** Drag-to-reorder for a list of rows (HTML drag and drop): a green line shows where the row will land. */
export function useReorder(count: number, onMove?: (from: number, to: number) => void) {
  const [drag, setDrag] = useState<{ from: number; over: number } | null>(null);
  const rowProps = (i: number) => onMove ? {
    draggable: true,
    onDragStart: (e: DragEvent) => { e.dataTransfer.effectAllowed = "move"; e.dataTransfer.setData("text/plain", String(i)); setDrag({ from: i, over: i }); },
    onDragOver: (e: DragEvent) => {
      if (!drag) return;
      e.preventDefault();
      const r = (e.currentTarget as HTMLElement).getBoundingClientRect();
      const over = e.clientY > r.top + r.height / 2 ? i + 1 : i;
      if (over !== drag.over) setDrag({ ...drag, over });
    },
    onDrop: (e: DragEvent) => {
      e.preventDefault();
      if (drag) { const to = drag.over > drag.from ? drag.over - 1 : drag.over; if (to !== drag.from) onMove(drag.from, to); }
      setDrag(null);
    },
    onDragEnd: () => setDrag(null),
  } : {};
  const rowClass = (i: number) => {
    if (!drag || drag.over === drag.from || drag.over === drag.from + 1) return "";
    return drag.over === i ? " drop-before" : drag.over === count && i === count - 1 ? " drop-after" : "";
  };
  return { rowProps, rowClass, dragging: !!drag };
}

// ---------------------------------------------------------------- search and sort inside a list

export type TrackSort = "custom" | "title" | "artist" | "album" | "duration";
const TRACK_SORTS: { id: TrackSort; label: string }[] = [
  { id: "custom", label: "Custom order" }, { id: "title", label: "Title" }, { id: "artist", label: "Artist" },
  { id: "album", label: "Album" }, { id: "duration", label: "Duration" },
];

/** Spotify's "Search in playlist" and sort, for a list of songs. [index] maps shown rows back to the list. */
export function useTrackView(tracks: SpTrack[], defaultLabel = "Custom order") {
  const [q, setQ] = useState("");
  const [sort, setSort] = useState<TrackSort>("custom");
  const [open, setOpen] = useState(false);
  const index = useMemo(() => {
    const needle = q.trim().toLowerCase();
    const idx = tracks.map((_, i) => i).filter((i) => {
      const t = tracks[i];
      return !needle || t.title.toLowerCase().includes(needle) || t.artists.join(" ").toLowerCase().includes(needle) || (t.album ?? "").toLowerCase().includes(needle);
    });
    const by: Record<TrackSort, ((a: SpTrack, b: SpTrack) => number) | null> = {
      custom: null,
      title: (a, b) => a.title.localeCompare(b.title),
      artist: (a, b) => (a.artists[0] ?? "").localeCompare(b.artists[0] ?? "") || a.title.localeCompare(b.title),
      album: (a, b) => (a.album ?? "").localeCompare(b.album ?? ""),
      duration: (a, b) => (a.durationMs ?? 0) - (b.durationMs ?? 0),
    };
    const cmp = by[sort];
    return cmp ? idx.sort((a, b) => cmp(tracks[a], tracks[b])) : idx;
  }, [tracks, q, sort]);
  const label = sort === "custom" ? defaultLabel : TRACK_SORTS.find((s) => s.id === sort)!.label;
  const tools = (
    <div className="list-tools">
      {open || q
        ? <div className="list-search"><Icon name="search" size={16} />
            <input autoFocus value={q} onChange={(e) => setQ(e.target.value)} placeholder="Search in list" onBlur={() => { if (!q) setOpen(false); }}
              onKeyDown={(e) => { if (e.key === "Escape") { setQ(""); setOpen(false); } }} />
            {q && <button className="icon-btn" onClick={() => setQ("")} aria-label="Clear"><Icon name="close" size={16} /></button>}</div>
        : <button className="icon-btn" onClick={() => setOpen(true)} title="Search in list"><Icon name="search" size={20} /></button>}
      <button className="sort-btn" onClick={(e) => showMenu(e, [{ label: "Sort by", header: true },
        ...TRACK_SORTS.map((s): MenuItem => ({ label: s.id === "custom" ? defaultLabel : s.label, checked: sort === s.id, onClick: () => setSort(s.id) }))])}>
        {label} <Icon name="list" size={18} /></button>
    </div>
  );
  const shown = useMemo(() => index.map((i) => tracks[i]), [index, tracks]);
  return { index, shown, tools, ordered: sort === "custom" && !q.trim(), filtering: !!q.trim() };
}

export function TrackTable({ tracks, ctx, showAlbum = true, showCover = true, numbered = true, onRemove, onRemoveMany, onMove, numbers }: { tracks: SpTrack[]; ctx: { name: string; id: string }; showAlbum?: boolean; showCover?: boolean; numbered?: boolean; onRemove?: (index: number) => void;
  /** Removes several selected rows at once (indexes into [tracks]). */
  onRemoveMany?: (indexes: number[]) => void;
  /** Lets the rows be dragged into a new order (your own playlists). */
  onMove?: (from: number, to: number) => void;
  /** The number shown on each row (when the list is sorted or filtered). */
  numbers?: number[] }) {
  const v = useStore(view);
  const liked = useStore(likes);
  const hid = useStore(hidden);
  const sv = useStore(saved);
  // Spotify's selection: click one, Ctrl+click to add, Shift+click for a range, Ctrl+A for all
  const [sel, setSel] = useState<Set<number>>(new Set());
  const anchor = useRef<number | null>(null);
  const sig = tracks.map((t) => t.spotifyId).join("|");      // a new list (not just a re-render) clears the selection
  useEffect(() => { setSel(new Set()); anchor.current = null; }, [sig]);
  const reorder = useReorder(tracks.length, onMove);
  function pick(e: MouseEvent, i: number) {
    if (e.shiftKey && anchor.current !== null) {
      const [a, b] = [Math.min(anchor.current, i), Math.max(anchor.current, i)];
      setSel(new Set(Array.from({ length: b - a + 1 }, (_, k) => a + k)));
      return;
    }
    if (e.ctrlKey || e.metaKey) {
      const next = new Set(sel);
      if (next.has(i)) next.delete(i); else next.add(i);
      setSel(next);
    } else setSel(new Set([i]));
    anchor.current = i;
  }
  function selectedSongs(rows: number[]) { return rows.map((i) => songOf(tracks[i])).filter((s): s is Song => !!s); }
  function bulkMenu(rows: number[]): MenuItem[] {
    const songs = selectedSongs(rows);
    const extra: MenuItem[] = [
      { label: `Save ${songs.length} to your Liked Songs`, icon: "addCircle", onClick: () => { songs.forEach((s) => { if (!likes.get().has(s.id)) toggleLike(s.id); }); notices.set(`Saved ${songs.length} songs to Liked Songs`); } },
      { label: "Play next", icon: "next", onClick: () => { controls.playNext(songs); notices.set("Playing next"); } },
    ];
    if (onRemoveMany) extra.push({ label: "", divider: true }, { label: `Remove ${rows.length} from this playlist`, icon: "trash", onClick: () => onRemoveMany(rows) });
    return listMenu(songs, extra);
  }
  function onKey(e: KeyboardEvent) {
    if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === "a") { e.preventDefault(); setSel(new Set(tracks.map((_, i) => i))); }
    else if (e.key === "Escape") setSel(new Set());
    else if (e.key === "Delete" && sel.size && (onRemoveMany || onRemove)) {
      e.preventDefault();
      const rows = [...sel];
      if (onRemoveMany) onRemoveMany(rows); else if (rows.length === 1) onRemove!(rows[0]);
    } else if (e.key === "Enter" && sel.size === 1) { const t = tracks[[...sel][0]]; if (songOf(t)) playTracks(tracks, t, ctx); }
  }
  return (
    <div className={"tracks" + (showAlbum ? "" : " no-album")} tabIndex={-1} onKeyDown={onKey}>
      <div className="track head">
        <span className="num">#</span><span>Title</span>{showAlbum && <span>Album</span>}<span className="dur"><Icon name="clock" size={16} /></span>
      </div>
      {tracks.map((t, i) => {
        const song = songOf(t);
        const isCurrent = !!song && v.song?.id === song.id;
        return (
          <div key={t.spotifyId + i} className={"track" + (song ? "" : " missing") + (song && hid.has(song.id) ? " hidden-song" : "") + (sel.has(i) ? " selected" : "") + reorder.rowClass(i)}
            {...reorder.rowProps(i)}
            onClick={(e) => pick(e, i)}
            onDoubleClick={() => song && playTracks(tracks, t, ctx)}
            onContextMenu={(e) => {
              if (sel.has(i) && sel.size > 1) { showMenu(e, bulkMenu([...sel].sort((a, b) => a - b))); return; }
              setSel(new Set([i])); anchor.current = i;
              if (song) showMenu(e, songMenu(song, {
              onRemove: onRemove ? () => onRemove(i) : undefined,
              albumRoute: openAlbum(t),
              artistRoute: t.artistIds?.[0] ? () => nav.go({ name: "artist", id: t.artistIds![0] }) : undefined,
            })); }}
            title={song ? undefined : "Not on your server yet"}>
            <span className="num">
              {isCurrent && v.isPlaying ? <span className="eq"><i /><i /><i /></span> : <span className={"n" + (isCurrent ? " accent" : "")}>{numbered ? (numbers?.[i] ?? i) + 1 : "•"}</span>}
              {song && <button className="row-play" onClick={(e) => { e.stopPropagation(); isCurrent ? controls.togglePlay() : playTracks(tracks, t, ctx); }}>
                <Icon name={isCurrent && v.isPlaying ? "pause" : "play"} size={16} /></button>}
            </span>
            <span className="title-cell">
              {showCover && <Cover src={t.image || artOf(song ?? undefined, 80)} size={40} />}
              <span className="tt">
                <span className={"t" + (isCurrent ? " accent" : "")}>{t.title}</span>
                <span className="a">{song && sv.has(song.id) && <span className="dl-mark" title="Downloaded"><Icon name="downloaded" size={12} /></span>}{t.artists.map((name, k) => (
                  <span key={k}>{k > 0 && ", "}<a onClick={(e) => { e.stopPropagation(); const id = t.artistIds?.[k]; if (id) nav.go({ name: "artist", id }); }}>{name}</a></span>
                ))}{!song && <span className="missing-tag"> · Not on your server</span>}{song && hid.has(song.id) && <span className="missing-tag"> · Hidden</span>}</span>
              </span>
            </span>
            {showAlbum && <span className="album-cell"><a onClick={(e) => { e.stopPropagation(); openAlbum(t)?.(); }}>{t.album}</a></span>}
            <span className="dur">
              {song && (liked.has(song.id)
                ? <button className="row-like on" title="Remove from Liked Songs" onClick={(e) => { e.stopPropagation(); toggleLike(song.id); }}><Icon name="check" size={16} /></button>
                : <button className="row-more" title="Save to Liked Songs" onClick={(e) => { e.stopPropagation(); toggleLike(song.id); }}><Icon name="addCircle" size={16} /></button>)}
              {t.durationMs ? formatTime(t.durationMs) : ""}
            </span>
          </div>
        );
      })}
    </div>
  );
}

/** Where a track's album opens: its Spotify album page, else the album on your server. */
function openAlbum(t: SpTrack): (() => void) | undefined {
  if (t.spotifyAlbumId) return () => nav.go({ name: "album", id: t.spotifyAlbumId! });
  if (t.local?.albumId) return () => nav.go({ name: "salbum", id: t.local!.albumId! });
  return undefined;
}

// ---------------------------------------------------------------- playlist, album, Liked Songs

interface CollectionData { kind: string; title: string; image?: string; liked?: boolean; owner?: string; tracks: SpTrack[]; total?: number; ctx: { name: string; id: string }; artistIds?: string[]; year?: string;
  /** Why some songs are missing from the list (from the server). */
  note?: string | null;
  /** What "Download missing" asks the server for. */
  get?: { kind: "playlist" | "album"; id: string };
  /** A Spotify playlist that can be saved as a playlist on your server; publicList: someone else's. */
  savePlaylist?: string; publicList?: boolean }

const NO_TRACKS: SpTrack[] = [];

export function CollectionPage({ route }: { route: Route }) {
  const key = route.name === "liked" ? "liked" : route.name === "playlist" || route.name === "album" ? `${route.name}:${route.id}` : null;
  const [reload, setReload] = useState(0);
  const [getting, setGetting] = useState(false);
  const res = useAsync<CollectionData>(key, async () => {
    if (route.name === "liked") {
      const l = await library.liked();
      return { kind: "Playlist", title: "Liked Songs", liked: true, owner: getSession()?.username, tracks: l.items, total: l.total, ctx: { name: "Liked Songs", id: "sp:liked:me" } };
    }
    if (route.name === "playlist") {
      const p = await library.playlist(route.id);
      return { kind: p.source === "catalog" ? "Public Playlist" : "Playlist", title: p.name, image: p.image, owner: p.owner, tracks: p.tracks ?? [],
        total: p.total, note: p.contentsReason, get: { kind: "playlist" as const, id: p.spotifyId }, ctx: { name: p.name, id: `sp:playlist:${p.spotifyId}` },
        savePlaylist: p.spotifyId, publicList: p.source === "catalog" };
    }
    if (route.name === "album") {
      const a = await library.album(route.id);
      return { kind: a.albumType === "single" ? "Single" : "Album", title: a.name, image: a.image, owner: a.artists.join(", "), year: a.year,
        tracks: a.tracks ?? [], total: a.totalTracks, ctx: { name: a.name, id: `sp:album:${a.spotifyId}` }, artistIds: a.tracks?.[0]?.artistIds,
        get: { kind: "album" as const, id: a.spotifyId } };
    }
    throw new Error("Unknown page");
  }, reload);
  const v = useStore(view);
  const [shuffle, setShuffle] = useState(false);
  const d = res.data;
  const dlKey = route.name === "liked" ? "sp:liked:me" : route.name === "playlist" ? `sp:playlist:${route.id}` : route.name === "album" ? `sp:album:${route.id}` : "";
  const keptHere = useStore(kept)[dlKey];
  useEffect(() => { if (d && keptHere) refreshKept(dlKey, d.tracks); }, [d, dlKey, !!keptHere]);
  const totalMs = useMemo(() => d?.tracks.reduce((s, t) => s + (t.durationMs ?? 0), 0) ?? 0, [d]);
  const tv = useTrackView(d?.tracks ?? NO_TRACKS, route.name === "album" ? "Album order" : "Custom order");
  if (!d) return res.error ? (keptHere ? <KeptPage k={keptHere} /> : <Failed message={res.error} />) : <Loading />;
  const playable = d.tracks.filter((t) => songOf(t)).length;
  const playingHere = v.contextId === d.ctx.id;
  const color = d.liked ? "#5038a0" : headerColor(d.ctx.id);
  const missing = d.tracks.filter(canDownload).length;
  const get = async () => {
    if (!d.get) return;
    setGetting(true);
    try {
      const r = await library.requestSongs(d.get.kind, d.get.id);
      notices.set(r.queued ? `Getting ${r.queued} song${r.queued === 1 ? "" : "s"} onto your server` : r.note || "Those songs are on their way already");
      invalidate(key ?? "");
      setReload((n) => n + 1);
    } catch (e) { notices.set((e as Error).message); }
    setGetting(false);
  };
  return (
    <div className="page collection" style={{ ["--hdr" as string]: color }}>
      <header className="hero">
        {d.liked ? <LikedCover size={232} /> : <Cover src={d.image} size={232} />}
        <div className="hero-text">
          <span className="kind">{d.kind}</span>
          <h1 className={d.title.length > 28 ? "long" : ""}>{d.title}</h1>
          <span className="meta">
            {d.owner && <b>{d.owner} • </b>}{d.year && `${d.year} • `}
            {`${d.total ?? d.tracks.length} songs, ${formatTotal(totalMs)}`}
            {playable < d.tracks.length && <span className="muted"> • {playable} on your server</span>}
          </span>
        </div>
      </header>
      <div className="actions">
        <PlayFab big playing={playingHere && v.isPlaying} onClick={() => playingHere ? controls.togglePlay() : playTracks(d.tracks, null, d.ctx, shuffle)} />
        <button className={"icon-btn" + (shuffle ? " accent dot" : "")} onClick={() => setShuffle(!shuffle)} title="Shuffle"><Icon name="shuffle" size={32} /></button>
        <DownloadButton listKey={dlKey} name={d.title} kind={d.kind} tracks={d.tracks} image={d.image} />
        {d.get && isAdmin() && missing > 0 && (
          <button className="get-btn" disabled={getting} onClick={get} title="Download the songs that aren't on your server (Soulseek, then YouTube)">
            <Icon name="download" size={18} />{getting ? "Starting…" : `Download ${missing} missing`}
          </button>
        )}
        <button className="icon-btn" title="More options" onClick={(e) => showMenu(e, listMenu(d.tracks.map(songOf).filter((s): s is Song => !!s),
          d.savePlaylist && playable > 0 ? [{ label: d.publicList ? "Save to Your Library" : "Save as server playlist", icon: "addCircle", onClick: async () => {
            try {
              const r = await library.savePlaylist(d.savePlaylist!);
              bumpPlaylists();
              notices.set(`Saved ${r.matched} of ${r.total} songs to Your Library`);
            } catch (err) { notices.set((err as Error).message); }
          } }] : []).concat(route.name !== "liked" ? [{ label: "", divider: true }, ...libraryItemMenu(libraryKey(route)!)] : []))}><Icon name="more" size={32} /></button>
        {tv.tools}
      </div>
      {d.note && <p className="page-note">{d.note}</p>}
      <TrackTable tracks={tv.shown} ctx={d.ctx} showAlbum={route.name !== "album"} showCover={route.name !== "album"} numbers={tv.ordered ? undefined : tv.index} />
    </div>
  );
}

// ---------------------------------------------------------------- Artist

/** Spotify's Download button on a list: a circled arrow, green when on, with progress while saving. */
export function DownloadButton({ listKey, name, kind, tracks, image }: { listKey: string; name: string; kind: string; tracks: SpTrack[]; image?: string }) {
  const k = useStore(kept);
  const s = useStore(saved);
  if (!offlineAvailable() || !tracks.some((t) => songOf(t))) return null;
  const on = !!k[listKey];
  const p = on ? progressOf(listKey, s) : null;
  const busy = !!p && p.done < p.total;
  return (
    <button className={"icon-btn dl-btn" + (on ? " on" : "")}
      title={on ? (busy ? `Downloading: ${p!.done} of ${p!.total}` : "Remove from Downloads") : "Download"}
      onClick={() => {
        if (on) { unkeep(listKey); notices.set(`Removed ${name} from Downloads`); }
        else { keep(listKey, name, kind, tracks, image); notices.set(`Downloading ${name}`); }
      }}>
      {busy
        ? <svg className="dl-ring" viewBox="0 0 32 32" width={32} height={32}><circle cx="16" cy="16" r="13" />
            <circle className="dl-done" cx="16" cy="16" r="13" strokeDasharray={`${(p!.done / Math.max(1, p!.total)) * 81.7} 81.7`} /></svg>
        : <Icon name={on ? "downloaded" : "downloadCircle"} size={32} />}
    </button>
  );
}

/** A downloaded list while the server can't be reached: what was saved on this computer. */
export function KeptPage({ k }: { k: Kept }) {
  const v = useStore(view);
  const ctx = { name: k.name, id: k.key };
  const playingHere = v.contextId === ctx.id;
  return (
    <div className="page collection" style={{ ["--hdr" as string]: headerColor(k.key) }}>
      <header className="hero">
        {k.key === "sp:liked:me" ? <LikedCover size={232} /> : <Cover src={k.image} size={232} />}
        <div className="hero-text">
          <span className="kind">{k.kind}</span>
          <h1 className={k.name.length > 28 ? "long" : ""}>{k.name}</h1>
          <span className="meta">Downloaded • {k.tracks.length} songs • the server can't be reached, so this is what's on this computer</span>
        </div>
      </header>
      <div className="actions">
        <PlayFab big playing={playingHere && v.isPlaying} onClick={() => playingHere ? controls.togglePlay() : playTracks(k.tracks, null, ctx)} />
      </div>
      <TrackTable tracks={k.tracks} ctx={ctx} />
    </div>
  );
}

/** Spotify's outlined Follow / Following button on an artist page. */
function FollowButton({ id, name, followed }: { id: string; name: string; followed: boolean }) {
  const [on, setOn] = useState(followed);
  const [busy, setBusy] = useState(false);
  useEffect(() => setOn(followed), [followed]);
  return (
    <button className={"follow-btn" + (on ? " on" : "")} disabled={busy}
      onClick={async () => { setBusy(true); if (await setFollowed(id, name, !on)) setOn(!on); setBusy(false); }}>
      {on ? "Following" : "Follow"}
    </button>
  );
}

export function ArtistPage({ id }: { id: string }) {
  const res = useAsync(`artist:${id}`, () => library.artist(id));
  const v = useStore(view);
  const [more, setMore] = useState(false);
  const a = res.data;
  if (!a) return res.error ? <Failed message={res.error} /> : <Loading />;
  const tracks = a.tracks ?? [];
  const ctx = { name: a.name, id: `sp:artist:${a.spotifyId}` };
  const playingHere = v.contextId === ctx.id;
  return (
    <div className="page collection artist" style={{ ["--hdr" as string]: headerColor(a.spotifyId) }}>
      <header className="hero">
        <Cover src={a.image} size={232} round icon="person" />
        <div className="hero-text">
          <span className="kind">Artist</span>
          <h1 className={a.name.length > 28 ? "long" : ""}>{a.name}</h1>
          <span className="meta">{a.local?.tracks ? `${a.local.tracks} songs on your server` : (a.genres ?? []).slice(0, 3).join(", ")}</span>
        </div>
      </header>
      <div className="actions">
        <PlayFab big playing={playingHere && v.isPlaying} onClick={() => playingHere ? controls.togglePlay() : playTracks(tracks, null, ctx)} />
        <FollowButton id={a.spotifyId} name={a.name} followed={!!a.followed} />
      </div>
      {tracks.length > 0 && <>
        <h2 className="sub-h">Popular</h2>
        <TrackTable tracks={more ? tracks : tracks.slice(0, 5)} ctx={ctx} showAlbum={false} />
        {tracks.length > 5 && <button className="link-btn" onClick={() => setMore(!more)}>{more ? "Show less" : "See more"}</button>}
      </>}
      {(a.albums ?? []).length > 0 && <Section title="Discography">{a.albums!.map((al) => <AlbumCard key={al.spotifyId} a={al} />)}</Section>}
    </div>
  );
}

// ---------------------------------------------------------------- Search

export function SearchPage({ q }: { q: string }) {
  const query = q.trim();
  const res = useAsync<SearchResult>(query ? `search:${query}` : null, () => library.search(query));
  if (!query) return <BrowsePage />;     // like Spotify: an empty search shows Browse all
  const r = res.data;
  if (!r) return res.error ? <Failed message={res.error} /> : <Loading />;
  const top = r.artists[0];
  const songs = r.tracks;
  const ctx = { name: `“${query}”`, id: `search:${query}` };
  if (!songs.length && !r.albums.length && !r.artists.length && !(r.playlists ?? []).length) {
    return <div className="center-fill muted"><p>No results for “{query}”</p>{r.catalogError && <p>{r.catalogError}</p>}</div>;
  }
  return (
    <div className="page search">
      <div className="search-top">
        {top && (
          <div className="top-result">
            <h2>Top result</h2>
            <div className="top-card" onClick={() => nav.go({ name: "artist", id: top.spotifyId })}>
              <Cover src={top.image} size={92} round icon="person" />
              <div className="top-name">{top.name}</div>
              <span className="tag">Artist</span>
            </div>
          </div>
        )}
        {songs.length > 0 && (
          <div className="top-songs">
            <h2>Songs</h2>
            <TrackTable tracks={songs.slice(0, 4)} ctx={ctx} showAlbum={false} numbered={false} />
          </div>
        )}
      </div>
      {songs.length > 4 && <div className="section"><h2>More songs</h2><TrackTable tracks={songs.slice(4)} ctx={ctx} /></div>}
      {r.artists.length > 0 && <Section title="Artists">{r.artists.map((a) => <ArtistCard key={a.spotifyId} a={a} />)}</Section>}
      {r.albums.length > 0 && <Section title="Albums">{r.albums.map((a) => <AlbumCard key={a.spotifyId} a={a} />)}</Section>}
      {(r.playlists ?? []).length > 0 && <Section title="Playlists">{r.playlists.map((p) => <PlaylistCard key={p.spotifyId} p={p} />)}</Section>}
    </div>
  );
}
