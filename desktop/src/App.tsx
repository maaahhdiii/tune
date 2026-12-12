import { useEffect, useMemo, useRef, useState, type FormEvent, type PointerEvent } from "react";
import { MixPage, PromptPage, StatsPage } from "./discover";
import { DownloadsPage, ImportPage, MissingPage } from "./ServerTools";
import { StemsPage } from "./Mixer";
import { send as sendListens } from "./listens";
import { kept, loadOffline, removeAll } from "./offline";
import { artistsVersion, loadHidden } from "./follows";
import * as api from "./api";
import { artOf, library, type Song } from "./api";
import * as C from "./connect";
import { controls, view } from "./connect";
import { Icon } from "./icons";
import { likes, loadLikes, stamp, stamps, toggleLike } from "./likes";
import { miniOpen, startMiniBridge, toggleMini } from "./mini";
import { ContextMenu, libraryItemMenu, showMenu, songMenu, type MenuItem } from "./menu";
import { createFolder, deleteFolder, extras, folderKey, layout, loadExtras, loadLayout, playlistCover, renameFolder } from "./playlists";
import { ArtistPage, Card, CollectionPage, Cover, HomePage, LikedCover, SearchPage, useReorder } from "./pages";
import { Dialogs, openDialog } from "./dialogs";
import { BrowsePage, GenrePage, LyricsPage, newestAdded, newSeen, RecentsPage, ServerAlbumPage, ServerPlaylistPage, SettingsPage, WhatsNewPage } from "./pages2";
import { played, privateSession, setSleep, sleep, stemsOn } from "./player";
import { newPlaylist, playlistsVersion, server } from "./server";
import { useStore } from "./store";
import { ago, formatTime, history, libraryKey, nav, useAsync, useRoute, type Route } from "./util";

// ---------------------------------------------------------------- app

export default function App() {
  const [signedIn, setSignedIn] = useState<boolean | null>(null);
  useEffect(() => { api.restore().then(setSignedIn); }, []);
  useEffect(() => {
    if (!signedIn) return;
    C.startConnect();
    loadLikes();
    loadHidden();
    loadOffline();
    void sendListens();
    startMiniBridge();
    return () => C.stopConnect();
  }, [signedIn]);
  if (signedIn === null) return <div className="boot" />;
  if (!signedIn) return <Login onDone={() => setSignedIn(true)} />;
  // signing out also removes the downloads, like Spotify and the phone
  return <Shell onSignOut={() => { C.stopConnect(); void removeAll(); api.signOut(); setSignedIn(false); }} />;
}

function Login({ onDone }: { onDone: () => void }) {
  const [server, setServer] = useState(api.getSession()?.server ?? "");
  const [user, setUser] = useState("");
  const [pass, setPass] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  async function submit(e: FormEvent) {
    e.preventDefault();
    setBusy(true); setError(null);
    try { await api.signIn(server, user, pass); onDone(); }
    catch (err: any) { setError(err?.message || "Couldn't sign in"); }
    finally { setBusy(false); }
  }
  return (
    <div className="login">
      <div className="drag-strip" />
      <form onSubmit={submit} className="login-card">
        <div className="logo"><Icon name="music" size={40} /></div>
        <h1>Log in to Tune</h1>
        <label>Server<input value={server} onChange={(e) => setServer(e.target.value)} placeholder="music.your-tailnet.ts.net" autoFocus /></label>
        <label>Username<input value={user} onChange={(e) => setUser(e.target.value)} autoComplete="username" /></label>
        <label>Password<input type="password" value={pass} onChange={(e) => setPass(e.target.value)} autoComplete="current-password" /></label>
        {error && <div className="error">{error}</div>}
        <button className="primary" disabled={busy || !server || !user || !pass}>{busy ? "Logging in…" : "Log In"}</button>
        <p className="muted small">The same account as the Tune app on your phone.</p>
      </form>
    </div>
  );
}

type RightPanel = "queue" | "activity" | null;

function Shell({ onSignOut }: { onSignOut: () => void }) {
  const [right, setRight] = useState<RightPanel>(() => (localStorage.getItem("tune.right") as RightPanel) || "queue");
  const [wide, setWide] = useState(false);          // Your Library expanded over the page
  const [full, setFull] = useState(false);          // full screen "now playing"
  useEffect(() => { localStorage.setItem("tune.right", right ?? ""); }, [right]);
  const v = useStore(view);
  const route = useRoute();
  // Your Library's "Recents": what you opened, and what you played from
  useEffect(() => { stamp(libraryKey(route)); }, [route]);
  useEffect(() => { if (v.contextId) stamp(v.contextId); }, [v.contextId]);
  useEffect(() => { setWide(false); }, [route]);
  useEffect(() => {
    const load = () => { loadExtras(); loadLayout(); };
    load();
    window.addEventListener("focus", load);
    return () => window.removeEventListener("focus", load);
  }, []);
  const toggle = (p: Exclude<RightPanel, null>) => setRight(right === p ? null : p);
  const toggleRef = useRef(toggle);
  toggleRef.current = toggle;
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => { if (shortcut(e, () => toggleRef.current("queue"))) e.preventDefault(); };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, []);
  return (
    <div className={"app" + (right ? " with-right" : "") + (wide ? " lib-wide" : "") + (v.remote ? " remote" : "")}>
      <TopBar onSignOut={onSignOut} activity={right === "activity"} onActivity={() => toggle("activity")} />
      <Sidebar wide={wide} onWide={setWide} />
      {!wide && <Main />}
      {right === "queue" && <QueuePanel onClose={() => setRight(null)} />}
      {right === "activity" && <ActivityPanel onClose={() => setRight(null)} />}
      <PlayerBar queueOpen={right === "queue"} onQueue={() => toggle("queue")} onFull={() => setFull(true)} />
      {full && <FullScreen onClose={() => setFull(false)} />}
      <ContextMenu />
      <Dialogs />
      <Notice />
    </div>
  );
}

/** Spotify's keyboard shortcuts (see SHORTCUTS in dialogs.tsx). Returns true when [e] was one. */
function shortcut(e: KeyboardEvent, toggleQueue: () => void): boolean {
  const t = e.target as HTMLElement | null;
  const typing = !!t && (t.tagName === "INPUT" || t.tagName === "TEXTAREA" || t.isContentEditable);
  const ctrl = e.ctrlKey || e.metaKey;
  const k = e.key.length === 1 ? e.key.toLowerCase() : e.key;
  const v = view.get();
  const vol = (d: number) => controls.setVolume(Math.max(0, Math.min(1, (v.volume ?? 0.7) + d)));
  if (ctrl && e.shiftKey && k === "ArrowDown") { if (typing) return false; controls.setVolume((v.volume ?? 0) > 0 ? 0 : 0.7); return true; }
  if (ctrl && !e.shiftKey && !e.altKey) {
    switch (k) {
      case "ArrowRight": if (typing) return false; controls.next(); return true;
      case "ArrowLeft": if (typing) return false; controls.previous(); return true;
      case "ArrowUp": if (typing) return false; vol(0.1); return true;
      case "ArrowDown": if (typing) return false; vol(-0.1); return true;
      case "s": controls.toggleShuffle(); return true;
      case "r": controls.cycleRepeat(); return true;
      case "n": createPlaylist(); return true;
      case ",": nav.go({ name: "settings" }); return true;
      case "/": openDialog({ kind: "shortcuts" }); return true;
    }
  }
  if (ctrl && e.shiftKey && k === "l") { if (v.song) { history.get().stack[history.get().at].name === "lyrics" ? nav.back() : nav.go({ name: "lyrics" }); } return true; }
  if (ctrl && e.altKey && k === "q") { toggleQueue(); return true; }
  if (typing) return false;
  if (e.shiftKey && !ctrl && !e.altKey && (k === "ArrowRight" || k === "ArrowLeft") && v.song) {
    controls.seek(Math.max(0, Math.min(v.durationMs, v.positionMs + (k === "ArrowRight" ? 5000 : -5000)))); return true;
  }
  if (e.altKey && e.shiftKey && !ctrl && e.code === "KeyB") { if (v.song) toggleLike(v.song.id); return true; }
  if (e.altKey && !e.shiftKey && !ctrl && k === "ArrowLeft") { nav.back(); return true; }
  if (e.altKey && !e.shiftKey && !ctrl && k === "ArrowRight") { nav.forward(); return true; }
  return false;
}

function Notice() {
  const msg = useStore(C.notices);
  useEffect(() => { if (msg) { const t = setTimeout(() => C.notices.set(null), 3000); return () => clearTimeout(t); } }, [msg]);
  return msg ? <div className="toast">{msg}</div> : null;
}

/** Closes a popup when you click anywhere else. */
function useAway(open: boolean, close: () => void) {
  const ref = useRef<HTMLDivElement>(null);
  useEffect(() => {
    if (!open) return;
    const away = (e: MouseEvent) => { if (ref.current && !ref.current.contains(e.target as Node)) close(); };
    const t = setTimeout(() => window.addEventListener("mousedown", away));
    return () => { clearTimeout(t); window.removeEventListener("mousedown", away); };
  }, [open, close]);
  return ref;
}

async function createPlaylist() {
  const id = await newPlaylist().catch(() => null);
  if (id) nav.go({ name: "splaylist", id }); else C.notices.set("Couldn't create a playlist");
}

// ---------------------------------------------------------------- top bar

function TopBar({ onSignOut, activity, onActivity }: { onSignOut: () => void; activity: boolean; onActivity: () => void }) {
  const route = useRoute();
  const h = useStore(history);
  const [text, setText] = useState(route.name === "search" ? route.q : "");
  const [menu, setMenu] = useState(false);
  const [account, setAccount] = useState(false);
  const priv = useStore(privateSession);
  const input = useRef<HTMLInputElement>(null);
  const newest = useAsync("new", () => server.newest(40));
  const seen = useStore(newSeen);
  const hasNew = newestAdded(newest.data) > seen;
  const menuRef = useAway(menu, () => setMenu(false));
  const accountRef = useAway(account, () => setAccount(false));
  useEffect(() => { if (route.name !== "search") setText(""); }, [route.name]);
  useEffect(() => {
    if (route.name !== "search" && !text) return;
    const t = setTimeout(() => nav.go({ name: "search", q: text }), 300);
    return () => clearTimeout(t);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [text]);
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => { if ((e.ctrlKey && e.key === "k") || (e.ctrlKey && e.key === "l")) { e.preventDefault(); input.current?.focus(); } };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, []);
  const s = api.getSession();
  const user = s?.username ?? "";
  const go = (f: () => void) => () => { setMenu(false); setAccount(false); f(); };
  return (
    <div className="topbar">
      <div className="top-left">
        <div className="menu-wrap" ref={menuRef}>
          <button className="icon-btn" onClick={() => setMenu(!menu)} aria-label="Menu"><Icon name="more" /></button>
          {menu && <div className="popup menu">
            <button className="menu-item" onClick={go(createPlaylist)}>New playlist</button>
            <button className="menu-item" onClick={go(() => nav.go({ name: "new" }))}>What's New</button>
            <button className="menu-item" onClick={go(() => nav.go({ name: "browse" }))}>Browse all</button>
            <button className="menu-item" onClick={go(() => nav.go({ name: "recents" }))}>Recently played</button>
            <div className="ctx-div" />
            <button className="menu-item" onClick={go(() => location.reload())}>Reload</button>
          </div>}
        </div>
        <button className="icon-btn" disabled={h.at === 0} onClick={nav.back} aria-label="Back"><Icon name="back" size={28} /></button>
        <button className="icon-btn" disabled={h.at >= h.stack.length - 1} onClick={nav.forward} aria-label="Forward"><Icon name="forward" size={28} /></button>
      </div>
      <div className="top-center">
        <button className={"home-btn" + (route.name === "home" ? " on" : "")} onClick={() => nav.go({ name: "home" })} aria-label="Home" title="Home">
          <Icon name={route.name === "home" ? "homeFilled" : "home"} size={26} />
        </button>
        <div className="searchbox" onClick={() => input.current?.focus()}>
          <Icon name="search" size={26} />
          <input ref={input} value={text} onChange={(e) => setText(e.target.value)} placeholder="What do you want to play?"
            onFocus={() => { if (route.name !== "search") nav.go({ name: "search", q: text }); }} />
          {text && <button className="icon-btn" onClick={() => setText("")} aria-label="Clear"><Icon name="close" size={20} /></button>}
          <span className="search-div" />
          <button className={"icon-btn browse-btn" + (route.name === "browse" || (route.name === "search" && !route.q) ? " on" : "")}
            onClick={(e) => { e.stopPropagation(); nav.go({ name: "browse" }); }} aria-label="Browse" title="Browse">
            <Icon name="browse" size={24} />
          </button>
        </div>
      </div>
      <div className="top-right">
        <button className={"icon-btn top-icon" + (route.name === "new" ? " on" : "")} onClick={() => nav.go({ name: "new" })} aria-label="What's New" title="What's New">
          <Icon name="bell" size={22} />{hasNew && <span className="badge" />}
        </button>
        <button className={"icon-btn top-icon" + (activity ? " on" : "")} onClick={onActivity} aria-label="Listening activity" title="Listening activity">
          <Icon name="people" size={22} />
        </button>
        <div className="menu-wrap" ref={accountRef}>
          <button className="avatar" title={user} onClick={() => setAccount(!account)}>
            {user.slice(0, 1).toUpperCase() || "♪"}
            {priv && <span className="private-badge"><Icon name="lock" size={10} /></span>}
          </button>
          {account && <div className="popup menu account">
            <div className="account-head">
              <span className="li-title">{user}</span>
              <span className="li-sub">{s?.server.replace(/^https?:\/\//, "")}</span>
            </div>
            <button className="menu-item" onClick={go(() => nav.go({ name: "recents" }))}>Recently played</button>
            <button className="menu-item" onClick={go(() => nav.go({ name: "stats" }))}>Your stats</button>
            <button className="menu-item row" onClick={go(() => { privateSession.set(!priv); C.notices.set(priv ? "Private session ended" : "Private session: nothing you play is recorded"); })}>
              <span>Private session</span>{priv && <Icon name="tick" size={18} className="accent" />}
            </button>
            <button className="menu-item" onClick={go(() => nav.go({ name: "settings" }))}>Settings</button>
            <div className="ctx-div" />
            <div className="menu-head small muted">Your server</div>
            <button className="menu-item" onClick={go(() => nav.go({ name: "missing" }))}>Missing music</button>
            <button className="menu-item" onClick={go(() => nav.go({ name: "downloads" }))}>Downloads</button>
            {api.isAdmin() && <button className="menu-item" onClick={go(() => nav.go({ name: "import" }))}>Import playlists</button>}
            <button className="menu-item" onClick={go(() => openDialog({ kind: "shortcuts" }))}>Keyboard shortcuts</button>
            <div className="ctx-div" />
            <button className="menu-item" onClick={go(onSignOut)}>Log out</button>
          </div>}
        </div>
      </div>
    </div>
  );
}

// ---------------------------------------------------------------- Your Library

type Kind = "playlists" | "albums" | "artists";
type Sort = "recents" | "added" | "alpha" | "creator";
const SORTS: { id: Sort; label: string }[] = [
  { id: "recents", label: "Recents" }, { id: "added", label: "Recently added" }, { id: "alpha", label: "Alphabetical" }, { id: "creator", label: "Creator" },
];
interface LibItem { key: string; title: string; sub: string; creator: string; image?: string; round?: boolean; kind: Kind; by: "you" | "spotify"; order: number; active: boolean; open: () => void;
  folder?: string; menu?: MenuItem[] }

function Sidebar({ wide, onWide }: { wide: boolean; onWide: (w: boolean) => void }) {
  const [filter, setFilter] = useState<Kind | null>(null);
  const [by, setBy] = useState<"you" | "spotify" | null>(null);
  const [q, setQ] = useState("");
  const [searching, setSearching] = useState(false);
  const [sort, setSort] = useState<Sort>(() => (localStorage.getItem("tune.libSort") as Sort) || "recents");
  const [grid, setGrid] = useState(() => localStorage.getItem("tune.libGrid") !== "0");
  const [creating, setCreating] = useState(false);
  const [createAt, setCreateAt] = useState({ top: 0, left: 0 });
  const [openFolder, setOpenFolder] = useState<string | null>(null);
  const [renaming, setRenaming] = useState<string | null>(null);
  const lay = useStore(layout);
  useStore(extras);
  const pv = useStore(playlistsVersion);
  const playlists = useAsync("lib:playlists", library.playlists);
  const mine = useAsync(`lib:splaylists:${pv}`, server.playlists);
  const albums = useAsync("lib:albums", library.albums);
  const av = useStore(artistsVersion);
  const kp = useStore(kept);
  const artists = useAsync(`lib:artists:${av}`, library.artists);
  const home = useAsync(`home:${av}`, library.home);
  const route = useRoute();
  const v = useStore(view);
  const st = useStore(stamps);
  const user = api.getSession()?.username ?? "";
  const createRef = useAway(creating, () => setCreating(false));
  useEffect(() => { localStorage.setItem("tune.libSort", sort); }, [sort]);
  useEffect(() => { localStorage.setItem("tune.libGrid", grid ? "1" : "0"); }, [grid]);

  const items = useMemo(() => {
    const list: LibItem[] = [];
    let n = 0;
    (mine.data ?? []).forEach((p) => list.push({ key: `srv:playlist:${p.id}`, title: p.name, sub: `Playlist • ${p.owner ?? user}`, creator: p.owner ?? user,
      image: playlistCover(p, 160), kind: "playlists", by: "you", order: n++,
      active: route.name === "splaylist" && route.id === p.id, open: () => nav.go({ name: "splaylist", id: p.id }) }));
    (playlists.data ?? []).forEach((p) => list.push({ key: `sp:playlist:${p.spotifyId}`, title: p.name, sub: `Playlist • ${p.owner ?? "Spotify"}`,
      creator: p.owner ?? "", image: p.image, kind: "playlists", by: "spotify", order: n++,
      active: route.name === "playlist" && route.id === p.spotifyId, open: () => nav.go({ name: "playlist", id: p.spotifyId }) }));
    (albums.data ?? []).forEach((a) => list.push({ key: `sp:album:${a.spotifyId}`, title: a.name, sub: `Album • ${a.artists.join(", ")}`,
      creator: a.artists[0] ?? "", image: a.image, kind: "albums", by: "spotify", order: n++,
      active: route.name === "album" && route.id === a.spotifyId, open: () => nav.go({ name: "album", id: a.spotifyId }) }));
    (artists.data ?? []).forEach((a) => list.push({ key: `sp:artist:${a.spotifyId}`, title: a.name, sub: "Artist", creator: a.name,
      image: a.image, round: true, kind: "artists", by: "spotify", order: n++,
      active: route.name === "artist" && route.id === a.spotifyId, open: () => nav.go({ name: "artist", id: a.spotifyId }) }));
    const listed = new Set(list.map((i) => i.key));
    Object.values(kp).forEach((k) => {
      if (listed.has(k.key) || k.key === "sp:liked:me") return;
      const [, kind, id] = k.key.split(":");
      const route = (k.key.startsWith("srv:") ? { name: "splaylist", id } : { name: kind, id }) as Route;
      list.push({ key: k.key, title: k.name, sub: `${k.kind} • downloaded`, creator: "", image: k.image, kind: kind === "album" ? "albums" : "playlists",
        by: k.key.startsWith("srv:") ? "you" : "spotify", order: n++, active: false, open: () => nav.go(route) });
    });
    const needle = q.trim().toLowerCase();
    // folders: their playlists live inside them, unless you're searching
    const inFolder = new Map<string, string>();
    lay.folders.forEach((f) => f.items.forEach((k) => inFolder.set(k, f.id)));
    const known = new Set(list.map((i) => i.key));
    if (!needle && !by && (!filter || filter === "playlists")) lay.folders.forEach((f) => list.push({
      key: folderKey(f.id), title: f.name, sub: `Folder • ${f.items.filter((k) => known.has(k)).length} playlists`, creator: user, kind: "playlists", by: "you",
      order: -1, active: openFolder === f.id, open: () => setOpenFolder(f.id), folder: f.id }));
    const shown = list.filter((i) => (!filter || i.kind === filter) && (!by || i.by === by)
      && (!needle || i.title.toLowerCase().includes(needle) || i.sub.toLowerCase().includes(needle))
      && (needle ? true : openFolder ? inFolder.get(i.key) === openFolder : !inFolder.has(i.key)));
    const cmp: Record<Sort, (a: LibItem, b: LibItem) => number> = {
      recents: (a, b) => (st[b.key] ?? 0) - (st[a.key] ?? 0) || a.order - b.order,
      added: (a, b) => a.order - b.order,
      alpha: (a, b) => a.title.localeCompare(b.title),
      creator: (a, b) => a.creator.localeCompare(b.creator) || a.title.localeCompare(b.title),
    };
    shown.sort(cmp[sort]);
    // pinned first, in the order you pinned them (like Spotify)
    const pin = (k: string) => { const i = lay.pins.indexOf(k); return i < 0 ? Infinity : i; };
    return shown.map((it, i) => ({ it, i })).sort((a, b) => (pin(a.it.key) - pin(b.it.key)) || a.i - b.i).map((x) => x.it);
  }, [filter, by, q, sort, st, mine.data, playlists.data, albums.data, artists.data, route, user, lay, openFolder, kp]);
  const folder = openFolder ? lay.folders.find((f) => f.id === openFolder) : undefined;
  useEffect(() => { if (openFolder && !folder) setOpenFolder(null); }, [openFolder, folder]);
  function itemMenu(e: React.MouseEvent, i: LibItem) {
    if (i.folder) {
      const id = i.folder;
      showMenu(e, [
        { label: "Rename", icon: "edit", onClick: () => setRenaming(id) },
        ...libraryItemMenu(i.key),
        { label: "", divider: true },
        { label: "Delete folder", icon: "trash", danger: true, onClick: async () => {
          if (!confirm(`Delete the folder "${i.title}"? The playlists in it stay in Your Library.`)) return;
          try { await deleteFolder(id); C.notices.set("Folder deleted"); } catch { C.notices.set("Couldn't save Your Library"); }
        } },
      ]);
    } else showMenu(e, libraryItemMenu(i.key));
  }
  async function newFolder() {
    try { const id = await createFolder(); setOpenFolder(null); setRenaming(id); } catch { C.notices.set("Couldn't create a folder"); }
  }
  const pinIcon = (key: string) => lay.pins.includes(key) ? <Icon name="pin" size={14} className="accent pin" /> : null;
  const titleOf = (i: LibItem) => renaming && i.folder === renaming
    ? <input className="lib-rename" autoFocus defaultValue={i.title} onClick={(e) => e.stopPropagation()}
        onBlur={(e) => { renameFolder(i.folder!, e.target.value).catch(() => C.notices.set("Couldn't rename the folder")); setRenaming(null); }}
        onKeyDown={(e) => { if (e.key === "Enter") (e.target as HTMLInputElement).blur(); if (e.key === "Escape") setRenaming(null); }} />
    : i.title;

  const likedTotal = home.data?.liked.total ?? 0;
  const showLiked = (!filter || filter === "playlists") && by !== "you" && (!q || "liked songs".includes(q.toLowerCase()));
  const sortLabel = SORTS.find((s) => s.id === sort)!.label;
  function sortMenu(e: React.MouseEvent) {
    const items: MenuItem[] = SORTS.map((s) => ({ label: s.label, checked: sort === s.id, onClick: () => setSort(s.id) }));
    if (wide) items.push({ label: "", divider: true }, { label: "List", icon: "list", checked: !grid, onClick: () => setGrid(false) },
      { label: "Grid", icon: "grid", checked: grid, onClick: () => setGrid(true) });
    showMenu(e, items);
  }
  const accentFor = (key: string) => v.contextId === key;
  const showGrid = wide && grid;
  return (
    <aside className={"panel sidebar" + (wide ? " wide" : "")}>
      <div className="lib-head">
        <span className="lib-title">Your Library</span>
        <div className="menu-wrap" ref={createRef}>
          <button className="create-btn" onClick={(e) => {
            const r = e.currentTarget.getBoundingClientRect();
            setCreateAt({ top: r.bottom + 8, left: Math.max(8, Math.min(r.left, window.innerWidth - 328)) });
            setCreating(!creating);
          }}><Icon name="plus" size={18} /><span>Create</span></button>
          {creating && <div className="popup menu create-menu" style={createAt}>
            <button className="create-item" onClick={() => { setCreating(false); createPlaylist(); }}>
              <span className="create-ico"><Icon name="music" size={24} /></span>
              <span className="li-text"><span className="li-title">Playlist</span><span className="li-sub">Create a playlist with songs</span></span>
            </button>
            <button className="create-item" onClick={() => { setCreating(false); nav.go({ name: "prompt", q: "" }); }}>
              <span className="create-ico"><Icon name="sparkle" size={24} /></span>
              <span className="li-text"><span className="li-title">Playlist from a prompt</span><span className="li-sub">Describe it, Tune picks the songs</span></span>
            </button>
            <button className="create-item" onClick={() => { setCreating(false); newFolder(); }}>
              <span className="create-ico"><Icon name="folder" size={24} /></span>
              <span className="li-text"><span className="li-title">Folder</span><span className="li-sub">Organise your playlists</span></span>
            </button>
          </div>}
        </div>
        <button className="icon-btn" onClick={() => onWide(!wide)} title={wide ? "Collapse Your Library" : "Expand Your Library"}>
          <Icon name={wide ? "collapse" : "expand"} size={18} />
        </button>
      </div>
      <div className="lib-filters">
        <div className="pills">
          {filter && <button className="pill x" onClick={() => { setFilter(null); setBy(null); }} aria-label="Clear filter"><Icon name="close" size={16} /></button>}
          {(["playlists", "albums", "artists"] as const).filter((f) => !filter || f === filter).map((f) => (
            <button key={f} className={"pill" + (filter === f ? " on" : "")} onClick={() => { setFilter(filter === f ? null : f); setBy(null); }}>
              {f[0].toUpperCase() + f.slice(1)}
            </button>
          ))}
          {filter === "playlists" && (["you", "spotify"] as const).map((b) => (
            <button key={b} className={"pill" + (by === b ? " on" : "")} onClick={() => setBy(by === b ? null : b)}>{b === "you" ? "By you" : "From Spotify"}</button>
          ))}
        </div>
        {wide && <div className="lib-tools inline">
          <div className="lib-search-box"><Icon name="search" size={18} /><input value={q} onChange={(e) => setQ(e.target.value)} placeholder="Search in Your Library" /></div>
          <button className="sort-btn" onClick={sortMenu}>{sortLabel} <Icon name={grid ? "grid" : "list"} size={18} /></button>
        </div>}
      </div>
      {!wide && <div className="lib-tools">
        {searching ? <div className="lib-search-box"><Icon name="search" size={16} /><input autoFocus value={q} onChange={(e) => setQ(e.target.value)} placeholder="Search in Your Library"
          onBlur={() => { if (!q) setSearching(false); }} /></div>
          : <button className="icon-btn" onClick={() => setSearching(true)} aria-label="Search in Your Library"><Icon name="search" size={20} /></button>}
        <button className="sort-btn" onClick={sortMenu}>{sortLabel} <Icon name="list" size={18} /></button>
      </div>}
      {folder && !q.trim() && <div className="folder-head">
        <button className="icon-btn" onClick={() => setOpenFolder(null)} aria-label="Back to Your Library"><Icon name="back" size={20} /></button>
        <span className="li-title">{folder.name}</span>
      </div>}
      <div className={"lib-list" + (showGrid ? " lib-grid" : "")}>
        {folder && !q.trim() && items.length === 0 && <p className="muted small pad">This folder is empty. Right-click a playlist and choose <b>Move to folder</b>.</p>}
        {showLiked && !folder && (showGrid
          ? <div className="card" onClick={() => nav.go({ name: "liked" })}>
              <div className="card-art"><LikedCover /></div>
              <div className={"card-title" + (accentFor("sp:liked:me") ? " accent" : "")}>Liked Songs</div>
              <div className="card-sub li-sub"><Icon name="pin" size={14} className="accent pin" />{user}</div>
            </div>
          : <div className={"lib-item" + (route.name === "liked" ? " active" : "")} onClick={() => nav.go({ name: "liked" })}>
              <LikedCover size={48} />
              <div className="li-text">
                <span className={"li-title" + (accentFor("sp:liked:me") ? " accent" : "")}>Liked Songs</span>
                <span className="li-sub"><Icon name="pin" size={14} className="accent pin" />{kp["sp:liked:me"] && <span className="lib-dl" title="Downloaded"><Icon name="downloaded" size={14} /></span>}Playlist • {likedTotal} songs</span>
              </div>
            </div>)}
        {items.map((i) => showGrid
          ? <Card key={i.key} title={i.title} subtitle={i.sub.replace(/^Playlist • /, "")} image={i.image} round={i.round} onOpen={i.open}
              icon={i.folder ? "folder" : undefined} onContextMenu={(e) => itemMenu(e, i)} />
          : (
            <div key={i.key} className={"lib-item" + (i.active ? " active" : "")} onClick={i.open} onContextMenu={(e) => itemMenu(e, i)}>
              <Cover src={i.image} size={48} round={i.round} icon={i.folder ? "folder" : i.round ? "person" : "music"} />
              <div className="li-text">
                <span className={"li-title" + (accentFor(i.key) ? " accent" : "")}>{titleOf(i)}</span>
                <span className="li-sub">{pinIcon(i.key)}{kp[i.key] && <span className="lib-dl" title="Downloaded"><Icon name="downloaded" size={14} /></span>}{i.sub}</span>
              </div>
              {accentFor(i.key) && v.isPlaying && <Icon name="volume" size={16} className="accent" />}
            </div>
          ))}
        {(playlists.error && !playlists.data) && <p className="muted small pad">{playlists.error}</p>}
      </div>
    </aside>
  );
}

// ---------------------------------------------------------------- the page in the middle

function Main() {
  const route = useRoute();
  const scroller = useRef<HTMLDivElement>(null);
  useEffect(() => { scroller.current?.scrollTo(0, 0); }, [route]);
  return (
    <main className="panel main" ref={scroller}>
      {route.name === "home" && <HomePage />}
      {route.name === "search" && <SearchPage q={route.q} />}
      {(route.name === "playlist" || route.name === "album" || route.name === "liked") && <CollectionPage key={JSON.stringify(route)} route={route} />}
      {route.name === "artist" && <ArtistPage key={route.id} id={route.id} />}
      {route.name === "new" && <WhatsNewPage />}
      {route.name === "browse" && <BrowsePage />}
      {route.name === "genre" && <GenrePage key={route.id} genre={route.id} />}
      {route.name === "salbum" && <ServerAlbumPage key={route.id} id={route.id} />}
      {route.name === "splaylist" && <ServerPlaylistPage key={route.id} id={route.id} />}
      {route.name === "recents" && <RecentsPage />}
      {route.name === "lyrics" && <LyricsPage />}
      {route.name === "stems" && <StemsPage />}
      {route.name === "settings" && <SettingsPage />}
      {route.name === "mix" && <MixPage key={route.id} id={route.id} />}
      {route.name === "stats" && <StatsPage />}
      {route.name === "prompt" && <PromptPage key={route.q} q={route.q} />}
      {route.name === "missing" && <MissingPage />}
      {route.name === "downloads" && <DownloadsPage />}
      {route.name === "import" && <ImportPage />}
    </main>
  );
}

// ---------------------------------------------------------------- right panel: queue / recently played

function QueuePanel({ onClose }: { onClose: () => void }) {
  const v = useStore(view);
  const recent = useStore(played);
  const [tab, setTab] = useState<"queue" | "recent">("queue");
  const song = v.song;
  const upNext = v.queue.slice(0, 80);
  const reorder = useReorder(upNext.length, v.remote ? undefined : (from, to) => controls.move(from, to));
  return (
    <aside className="panel right">
      <div className="right-head">
        <div className="tabs">
          <button className={"tab" + (tab === "queue" ? " on" : "")} onClick={() => setTab("queue")}>Queue</button>
          <button className={"tab" + (tab === "recent" ? " on" : "")} onClick={() => setTab("recent")}>Recently played</button>
        </div>
        <button className="icon-btn" onClick={onClose} aria-label="Close"><Icon name="close" size={20} /></button>
      </div>
      <div className="right-body">
        {tab === "queue" && <>
          {v.remote && <div className="remote-note"><Icon name={v.remote.kind === "phone" ? "phone" : "computer"} size={16} /> Playing on {v.remote.name}</div>}
          {song ? <>
            <h3>Now playing</h3>
            <QueueRow song={song} current playing={v.isPlaying} />
          </> : <div className="empty-panel"><h3>Add to your queue</h3><p className="muted small">Right-click a song and choose "Add to queue" to see it here.</p></div>}
          {v.queue.length > 0 && <>
            <div className="q-head"><h3>Next{v.contextName ? ` from: ${v.contextName}` : ""}</h3>
              <button className="link-btn small" onClick={() => controls.clearQueue()}>Clear queue</button></div>
            {upNext.map((s, i) => <QueueRow key={s.id + ":" + i} song={s} onPlay={() => controls.skipTo(i)} onRemove={() => controls.remove(i)}
              sub={s.suggested === "smart" ? "Smart Shuffle" : s.suggested === "autoplay" ? "Autoplay" : undefined}
              drag={reorder.rowProps(i)} className={reorder.rowClass(i)} />)}
          </>}
        </>}
        {tab === "recent" && (recent.length
          ? recent.map((p) => <QueueRow key={p.song.id + p.at} song={p.song} sub={ago(new Date(p.at).toISOString())}
              onPlay={() => controls.play([p.song], 0, { contextName: p.contextName, contextId: p.contextId })} />)
          : <div className="empty-panel"><p className="muted small">Songs you play on this computer show up here.</p></div>)}
      </div>
    </aside>
  );
}

function QueueRow({ song, current, playing, sub, onPlay, onRemove, drag, className }: { song: Song; current?: boolean; playing?: boolean; sub?: string; onPlay?: () => void; onRemove?: () => void;
  drag?: ReturnType<ReturnType<typeof useReorder>["rowProps"]>; className?: string }) {
  return (
    <div className={"q-row" + (className ?? "")} {...drag} onDoubleClick={onPlay} onContextMenu={(e) => showMenu(e, songMenu(song))}>
      <div className="q-art">
        <Cover src={artOf(song, 120)} size={48} />
        {onPlay && <button className="q-play" onClick={onPlay} aria-label="Play"><Icon name="play" size={20} /></button>}
      </div>
      <div className="li-text">
        <span className={"li-title" + (current ? " accent" : "")}>{song.title}</span>
        <span className="li-sub">{song.artist}{sub ? ` • ${sub}` : ""}</span>
      </div>
      {current && playing && <span className="eq"><i /><i /><i /></span>}
      {onRemove && <button className="icon-btn hover-only" onClick={onRemove} aria-label="Remove from queue"><Icon name="close" size={18} /></button>}
    </div>
  );
}

// ---------------------------------------------------------------- right panel: listening activity (your devices)

function ActivityPanel({ onClose }: { onClose: () => void }) {
  const devices = useStore(C.devices);
  const connected = useStore(C.connected);
  const v = useStore(view);
  return (
    <aside className="panel right">
      <div className="right-head">
        <span className="right-title">Listening activity</span>
        <button className="icon-btn" onClick={onClose} aria-label="Close"><Icon name="close" size={20} /></button>
      </div>
      <div className="right-body activity">
        <p className="muted act-lead">What's playing on your other devices signed in as {api.getSession()?.username}.</p>
        {devices.map((d) => {
          const s = d.state?.song;
          const here = v.remote?.id === d.id;
          return (
            <div key={d.id} className="act-row">
              <div className="act-avatar"><Icon name={d.kind === "phone" ? "phone" : "computer"} size={22} />{d.state?.isPlaying && <span className="act-live" />}</div>
              <div className="li-text">
                <span className="li-title">{d.name}</span>
                {s ? <>
                  <span className="li-sub act-song">{s.title} • {s.artist}</span>
                  <span className="li-sub small"><Icon name="music" size={12} /> {d.state?.contextName || s.album || "Tune"}</span>
                </> : <span className="li-sub">Not playing</span>}
                {s && <div className="act-btns">
                  <button className="link-btn small" onClick={() => { C.target.set({ device: d, receivedAt: Date.now() }); C.transferTo(null); }}>Play here</button>
                  {!here && <button className="link-btn small" onClick={() => C.target.set({ device: d, receivedAt: Date.now() })}>Control</button>}
                </div>}
              </div>
              <div className="act-side">
                {d.state?.isPlaying ? <span className="eq"><i /><i /><i /></span> : <span className="muted small">{s ? "Paused" : ""}</span>}
              </div>
            </div>
          );
        })}
        {devices.length === 0 && <div className="act-empty">
          {[0, 1, 2].map((i) => <div key={i} className="act-ghost"><div className="act-avatar"><Icon name="person" size={22} /></div><div className="ghost-lines"><i /><i /><i /></div></div>)}
          <p className="muted">{connected ? "Open Tune on your phone, signed in as you, and what it plays shows up here." : "Connecting to your server…"}</p>
        </div>}
      </div>
    </aside>
  );
}

// ---------------------------------------------------------------- player bar

function PlayerBar({ queueOpen, onQueue, onFull }: { queueOpen: boolean; onQueue: () => void; onFull: () => void }) {
  const v = useStore(view);
  const liked = useStore(likes);
  const route = useRoute();
  const [devicesOpen, setDevicesOpen] = useState(false);
  const song = v.song;
  const isLiked = !!song && liked.has(song.id);
  const lyricsOn = route.name === "lyrics";
  const mixerOn = route.name === "stems";
  const stemsPlaying = useStore(stemsOn);
  const miniIsOpen = useStore(miniOpen);

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      const tag = (e.target as HTMLElement)?.tagName;
      if (e.code === "Space" && tag !== "INPUT" && tag !== "TEXTAREA") { e.preventDefault(); controls.togglePlay(); }
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, []);

  return (
    <footer className="playerbar">
      <div className="pb-left">
        {song && <>
          <Cover src={artOf(song, 160)} size={56} />
          <div className="li-text">
            <a className="li-title" onClick={() => song.albumId && nav.go({ name: "salbum", id: song.albumId })}>{song.title}</a>
            <span className="li-sub">{song.artist}</span>
          </div>
          <button className={"icon-btn" + (isLiked ? " accent" : "")} onClick={() => toggleLike(song.id)}
            aria-label={isLiked ? "Remove from Liked Songs" : "Add to Liked Songs"}>
            <Icon name={isLiked ? "check" : "addCircle"} size={20} />
          </button>
        </>}
      </div>
      <div className="pb-center">
        <div className="pb-controls">
          <button className={"icon-btn" + (v.shuffle ? " accent dot" : "")} onClick={controls.toggleShuffle}
            aria-label={v.smart ? "Disable shuffle" : v.shuffle ? "Enable Smart Shuffle" : "Enable shuffle"}
            title={v.smart ? "Smart Shuffle: on" : v.shuffle ? "Shuffle: on" : "Shuffle"}><Icon name={v.smart ? "smartShuffle" : "shuffle"} size={20} /></button>
          <button className="icon-btn" onClick={controls.previous} aria-label="Previous"><Icon name="prev" size={24} /></button>
          <button className="play-btn" onClick={controls.togglePlay} disabled={!song} aria-label={v.isPlaying ? "Pause" : "Play"}>
            <Icon name={v.isPlaying ? "pause" : "play"} size={20} />
          </button>
          <button className="icon-btn" onClick={controls.next} aria-label="Next"><Icon name="next" size={24} /></button>
          <button className={"icon-btn" + (v.repeat !== "off" ? " accent dot" : "")} onClick={controls.cycleRepeat} aria-label="Repeat">
            <Icon name={v.repeat === "one" ? "repeatOne" : "repeat"} size={20} />
          </button>
        </div>
        <div className="pb-progress">
          <span className="time">{formatTime(v.positionMs)}</span>
          <Slider value={v.durationMs > 0 ? v.positionMs / v.durationMs : 0} onChange={(f) => controls.seek(f * v.durationMs)} disabled={!song} />
          <span className="time">{formatTime(v.durationMs)}</span>
        </div>
      </div>
      <div className="pb-right">
        <button className={"icon-btn" + (lyricsOn ? " accent dot" : "")} disabled={!song} title="Lyrics"
          onClick={() => lyricsOn ? nav.back() : nav.go({ name: "lyrics" })}><Icon name="mic" size={20} /></button>
        <button className={"icon-btn" + (mixerOn || stemsPlaying ? " accent" : "") + (mixerOn ? " dot" : "")} disabled={!song}
          title={stemsPlaying ? "Instrument mixer (on)" : "Instrument mixer"} aria-label="Instrument mixer"
          onClick={() => mixerOn ? nav.back() : nav.go({ name: "stems" })}><Icon name="mixer" size={20} /></button>
        <button className={"icon-btn" + (queueOpen ? " accent dot" : "")} onClick={onQueue} title="Queue"><Icon name="queue" size={20} /></button>
        <div className="devices-wrap">
          <button className={"icon-btn" + (v.remote ? " accent" : "")} onClick={() => setDevicesOpen(!devicesOpen)} title="Connect to a device">
            <Icon name={v.remote ? (v.remote.kind === "phone" ? "phone" : "computer") : "devices"} size={20} />
          </button>
          {devicesOpen && <DevicesMenu onClose={() => setDevicesOpen(false)} />}
        </div>
        <SleepTimer />
        <Volume />
        {window.tune.mini && <button className={"icon-btn" + (miniIsOpen ? " accent dot" : "")} onClick={toggleMini}
          title={miniIsOpen ? "Close Miniplayer" : "Open Miniplayer"}><Icon name="miniplayer" size={20} /></button>}
        <button className="icon-btn" disabled={!song} onClick={onFull} title="Full screen"><Icon name="fullscreen" size={20} /></button>
      </div>
      {v.remote && (
        <div className="remote-bar">
          <Icon name={v.remote.kind === "phone" ? "phone" : "computer"} size={16} /> Playing on {v.remote.name}
        </div>
      )}
    </footer>
  );
}

const SLEEP_MINUTES = [5, 10, 15, 30, 45, 60];

/** Spotify's sleep timer: stop after some minutes, or at the end of the song. */
function SleepTimer() {
  const s = useStore(sleep);
  const v = useStore(view);
  const [open, setOpen] = useState(false);
  const ref = useAway(open, () => setOpen(false));
  const [, tick] = useState(0);
  useEffect(() => { if (!s?.endsAt) return; const t = setInterval(() => tick((n) => n + 1), 15_000); return () => clearInterval(t); }, [s?.endsAt]);
  if (v.remote) return null;
  const left = s?.endsAt ? Math.max(1, Math.round((s.endsAt - Date.now()) / 60_000)) : 0;
  const pick = (m: number | "end" | null) => () => {
    setOpen(false); setSleep(m);
    C.notices.set(m === null ? "Sleep timer turned off" : m === "end" ? "Your sleep timer is set: end of song" : `Your sleep timer is set: ${m} min`);
  };
  return (
    <div className="menu-wrap" ref={ref}>
      <button className={"icon-btn" + (s ? " accent dot" : "")} onClick={() => setOpen(!open)}
        title={s ? (s.endOfSong ? "Sleep timer: end of song" : `Sleep timer: ${left} min left`) : "Sleep timer"}><Icon name="timer" size={20} /></button>
      {open && <div className="popup menu sleep-menu">
        <div className="menu-label">Stop audio in</div>
        {SLEEP_MINUTES.map((m) => <button key={m} className="menu-item row" onClick={pick(m)}><span>{m} minutes</span></button>)}
        <button className="menu-item row" onClick={pick("end")}><span>End of song</span>{s?.endOfSong && <Icon name="tick" size={18} className="accent" />}</button>
        {s && <><div className="ctx-div" /><button className="menu-item" onClick={pick(null)}>Turn off timer{s.endsAt ? ` (${left} min left)` : ""}</button></>}
      </div>}
    </div>
  );
}

function Volume() {
  const v = useStore(view);
  const last = useRef(0.7);
  const vol = v.volume;
  if (v.remote && vol === undefined) return <div className="volume" />;   // a phone: its volume stays on the phone
  const value = vol ?? 0;
  if (value > 0) last.current = value;
  return (
    <div className="volume">
      <button className="icon-btn" onClick={() => controls.setVolume(value > 0 ? 0 : last.current)} aria-label={value > 0 ? "Mute" : "Unmute"}>
        <Icon name={value === 0 ? "volumeOff" : value < 0.5 ? "volumeLow" : "volume"} size={20} />
      </button>
      <Slider value={value} onChange={controls.setVolume} live />
    </div>
  );
}

/** Spotify's thin bar: white, green on hover, with a knob while hovered or dragged. */
function Slider({ value, onChange, disabled, live }: { value: number; onChange: (f: number) => void; disabled?: boolean; live?: boolean }) {
  const ref = useRef<HTMLDivElement>(null);
  const [drag, setDrag] = useState<number | null>(null);
  const shown = drag ?? Math.max(0, Math.min(1, value || 0));
  function frac(x: number) {
    const r = ref.current!.getBoundingClientRect();
    return Math.max(0, Math.min(1, (x - r.left) / r.width));
  }
  function down(e: PointerEvent) {
    if (disabled) return;
    (e.target as HTMLElement).setPointerCapture(e.pointerId);
    const f = frac(e.clientX);
    setDrag(f);
    if (live) onChange(f);
  }
  function move(e: PointerEvent) {
    if (drag === null) return;
    const f = frac(e.clientX);
    setDrag(f);
    if (live) onChange(f);
  }
  function up(e: PointerEvent) {
    if (drag === null) return;
    onChange(frac(e.clientX));
    setDrag(null);
  }
  return (
    <div className={"slider" + (drag !== null ? " dragging" : "") + (disabled ? " disabled" : "")} ref={ref}
      onPointerDown={down} onPointerMove={move} onPointerUp={up}>
      <div className="track-bg"><div className="track-fill" style={{ width: `${shown * 100}%` }} /></div>
      <div className="knob" style={{ left: `${shown * 100}%` }} />
    </div>
  );
}

// ---------------------------------------------------------------- full screen

function FullScreen({ onClose }: { onClose: () => void }) {
  const v = useStore(view);
  const liked = useStore(likes);
  const song = v.song;
  useEffect(() => {
    document.documentElement.requestFullscreen?.().catch(() => {});
    const key = (e: KeyboardEvent) => { if (e.key === "Escape") onClose(); };
    let entered = false;
    const change = () => { if (document.fullscreenElement) entered = true; else if (entered) onClose(); };
    window.addEventListener("keydown", key);
    document.addEventListener("fullscreenchange", change);
    return () => {
      window.removeEventListener("keydown", key);
      document.removeEventListener("fullscreenchange", change);
      if (document.fullscreenElement) document.exitFullscreen().catch(() => {});
    };
  }, [onClose]);
  if (!song) return null;
  const art = artOf(song, 800);
  return (
    <div className="fullscreen">
      {art && <img className="fs-bg" src={art} alt="" />}
      <div className="fs-shade" />
      <div className="fs-top">
        <span className="fs-from">{v.contextName ? <>PLAYING FROM <b>{v.contextName}</b></> : "NOW PLAYING"}</span>
      </div>
      <div className="fs-main">
        <Cover src={art} size={300} />
        <div className="fs-text">
          <h1>{song.title}</h1>
          <h2>{song.artist}</h2>
        </div>
      </div>
      <div className="fs-bottom">
        <div className="pb-progress">
          <span className="time">{formatTime(v.positionMs)}</span>
          <Slider value={v.durationMs > 0 ? v.positionMs / v.durationMs : 0} onChange={(f) => controls.seek(f * v.durationMs)} />
          <span className="time">{formatTime(v.durationMs)}</span>
        </div>
        <div className="fs-controls">
          <button className={"icon-btn" + (liked.has(song.id) ? " accent" : "")} onClick={() => toggleLike(song.id)}><Icon name={liked.has(song.id) ? "check" : "addCircle"} size={28} /></button>
          <div className="pb-controls">
            <button className={"icon-btn" + (v.shuffle ? " accent dot" : "")} onClick={controls.toggleShuffle} aria-label="Shuffle"><Icon name="shuffle" size={28} /></button>
            <button className="icon-btn" onClick={controls.previous} aria-label="Previous"><Icon name="prev" size={36} /></button>
            <button className="play-btn big" onClick={controls.togglePlay} aria-label={v.isPlaying ? "Pause" : "Play"}><Icon name={v.isPlaying ? "pause" : "play"} size={32} /></button>
            <button className="icon-btn" onClick={controls.next} aria-label="Next"><Icon name="next" size={36} /></button>
            <button className={"icon-btn" + (v.repeat !== "off" ? " accent dot" : "")} onClick={controls.cycleRepeat} aria-label="Repeat"><Icon name={v.repeat === "one" ? "repeatOne" : "repeat"} size={28} /></button>
          </div>
          <button className="icon-btn" onClick={onClose} title="Exit full screen"><Icon name="fullscreenExit" size={28} /></button>
        </div>
      </div>
    </div>
  );
}

// ---------------------------------------------------------------- Connect menu

function DevicesMenu({ onClose }: { onClose: () => void }) {
  const devices = useStore(C.devices);
  const connected = useStore(C.connected);
  const v = useStore(view);
  const myName = useStore(C.deviceName);
  const ref = useAway(true, onClose);
  const others = devices.filter((d) => d.id !== v.remote?.id);
  const pick = (id: string | null) => { C.transferTo(id); onClose(); };
  return (
    <div className="popup devices" ref={ref}>
      <h3>Connect to a device</h3>
      <div className="dev current">
        <span className="dev-icon live"><Icon name={v.remote ? (v.remote.kind === "phone" ? "phone" : "computer") : "computer"} size={28} /></span>
        <div className="li-text">
          <span className="muted small">Current device</span>
          <span className="li-title accent">{v.remote ? v.remote.name : "This computer"}</span>
        </div>
      </div>
      {(v.remote || others.length > 0) && <h4>Select another device</h4>}
      {v.remote && (
        <button className="dev" onClick={() => pick(null)}>
          <span className="dev-icon"><Icon name="computer" size={24} /></span>
          <div className="li-text"><span className="li-title">This computer</span><span className="li-sub">{myName}</span></div>
        </button>
      )}
      {others.map((d) => (
        <button key={d.id} className="dev" onClick={() => pick(d.id)}>
          <span className="dev-icon"><Icon name={d.kind === "phone" ? "phone" : "computer"} size={24} /></span>
          <div className="li-text">
            <span className="li-title">{d.name}</span>
            <span className="li-sub">{d.state?.song ? `${d.state.isPlaying ? "Playing" : "Paused"} · ${d.state.song.title}` : "Tune"}</span>
          </div>
        </button>
      ))}
      {!v.remote && others.length === 0 && (
        <p className="muted small">{connected ? "No other devices found. Open Tune on your phone, signed in as you, and it shows up here."
          : "Connecting to your server…"}</p>
      )}
    </div>
  );
}
