// Spotify's right-click menu: one at a time, at the pointer, with sub-menus that open on hover.
import { hidden, setHidden } from "./follows";
import { useEffect, useLayoutEffect, useRef, useState } from "react";
import type { Song } from "./api";
import { controls } from "./connect";
import { Icon, type IconName } from "./icons";
import { likes, toggleLike } from "./likes";
import { openDialog } from "./dialogs";
import { addSongs, canEdit, createFolder, folderOf, isPinned, layout, moveToFolder, togglePin } from "./playlists";
import { bumpPlaylists, newPlaylist, radioFor, server, type SPlaylist } from "./server";
import { notices } from "./connect";
import { Store, useStore } from "./store";
import { invalidate, nav } from "./util";

export interface MenuItem {
  label: string; icon?: IconName; onClick?: () => void; danger?: boolean; checked?: boolean;
  /** a sub-menu, loaded when it opens (e.g. your playlists) */
  submenu?: () => Promise<MenuItem[]> | MenuItem[];
  divider?: boolean;
  /** a small grey heading, not clickable */
  header?: boolean;
}
interface Open { x: number; y: number; items: MenuItem[] }
const open = new Store<Open | null>(null);

export function showMenu(e: { clientX: number; clientY: number; preventDefault(): void; stopPropagation(): void }, items: MenuItem[]) {
  e.preventDefault(); e.stopPropagation();
  open.set({ x: e.clientX, y: e.clientY, items });
}
export const closeMenu = () => open.set(null);

export function ContextMenu() {
  const m = useStore(open);
  useEffect(() => {
    if (!m) return;
    const away = (e: MouseEvent) => { if (!(e.target as HTMLElement).closest?.(".ctx")) closeMenu(); };
    const key = (e: KeyboardEvent) => { if (e.key === "Escape") closeMenu(); };
    const t = setTimeout(() => { window.addEventListener("mousedown", away); window.addEventListener("keydown", key); window.addEventListener("blur", closeMenu); });
    return () => { clearTimeout(t); window.removeEventListener("mousedown", away); window.removeEventListener("keydown", key); window.removeEventListener("blur", closeMenu); };
  }, [m]);
  if (!m) return null;
  return <MenuList items={m.items} x={m.x} y={m.y} />;
}

function MenuList({ items, x, y, side }: { items: MenuItem[]; x: number; y: number; side?: "left" }) {
  const ref = useRef<HTMLDivElement>(null);
  const [pos, setPos] = useState({ left: x, top: y });
  const [sub, setSub] = useState<{ i: number; items: MenuItem[]; x: number; y: number } | null>(null);
  // keep the menu on screen
  useLayoutEffect(() => {
    const r = ref.current!.getBoundingClientRect();
    let left = side === "left" ? x - r.width : x;
    let top = y;
    if (left + r.width > window.innerWidth - 8) left = Math.max(8, x - r.width);
    if (top + r.height > window.innerHeight - 8) top = Math.max(8, window.innerHeight - 8 - r.height);
    setPos({ left, top });
  }, [x, y, side, items]);
  async function hover(i: number, it: MenuItem, el: HTMLElement) {
    if (!it.submenu) { setSub(null); return; }
    const r = el.getBoundingClientRect();
    const list = await it.submenu();
    const right = r.right + 200 < window.innerWidth;
    setSub({ i, items: list, x: right ? r.right : r.left, y: r.top - 4 });
  }
  return (
    <>
      <div className="popup ctx" ref={ref} style={{ position: "fixed", left: pos.left, top: pos.top }}>
        {items.map((it, i) => it.divider ? <div key={i} className="ctx-div" /> : it.header ? <div key={i} className="menu-label">{it.label}</div> : (
          <button key={i} className={"menu-item ctx-item" + (it.danger ? " danger" : "") + (sub?.i === i ? " open" : "")}
            onMouseEnter={(e) => hover(i, it, e.currentTarget)}
            onClick={() => { if (it.submenu) return; closeMenu(); it.onClick?.(); }}>
            {it.icon ? <Icon name={it.icon} size={16} /> : <span className="ctx-pad" />}
            <span className="ctx-label">{it.label}</span>
            {it.checked && <Icon name="tick" size={16} className="accent" />}
            {it.submenu && <Icon name="forward" size={16} />}
          </button>
        ))}
      </div>
      {sub && <MenuList items={sub.items} x={sub.x} y={sub.y} />}
    </>
  );
}

// ---------------------------------------------------------------- the song menu

/** Your Tune playlists, to add [songs] to. */
async function playlistItems(songs: Song[]): Promise<MenuItem[]> {
  const lists: SPlaylist[] = await server.playlists().catch(() => []);
  const create: MenuItem = {
    label: "New playlist", icon: "plus", onClick: async () => {
      const id = await newPlaylist();
      if (!id) return;
      await server.addToPlaylist(id, songs.map((s) => s.id));
      invalidate(`splaylist:${id}`); bumpPlaylists();
      nav.go({ name: "splaylist", id });
    },
  };
  return [create, { label: "", divider: true }, ...lists.filter(canEdit).map((p) => ({
    label: p.name, onClick: async () => {
      try {
        await addSongs(p, songs.map((s) => s.id));
        notices.set(`Added to ${p.name}`);
      } catch (e) { notices.set((e as Error).message || `Couldn't add to ${p.name}`); }
    },
  }))];
}

export function songMenu(song: Song, extra: { onRemove?: () => void; albumRoute?: () => void; artistRoute?: () => void } = {}): MenuItem[] {
  const liked = likes.get().has(song.id);
  const items: MenuItem[] = [
    { label: "Add to playlist", icon: "playlistAdd", submenu: () => playlistItems([song]) },
  ];
  if (extra.onRemove) items.push({ label: "Remove from this playlist", icon: "trash", onClick: extra.onRemove });
  items.push(
    { label: liked ? "Remove from your Liked Songs" : "Save to your Liked Songs", icon: liked ? "check" : "addCircle", onClick: () => toggleLike(song.id) },
    { label: "Add to queue", icon: "queue", onClick: () => { controls.addToQueue([song]); notices.set("Added to queue"); } },
    { label: "Play next", icon: "next", onClick: () => { controls.playNext([song]); notices.set("Playing next"); } },
    { label: "", divider: true },
  );
  items.push({ label: "Go to song radio", icon: "radio", onClick: () => startRadio(song) });
  const isHidden = hidden.get().has(song.id);
  items.push({ label: isHidden ? "Unhide song" : "Hide song", icon: isHidden ? "eye" : "eyeOff", onClick: () => setHidden(song, !isHidden) });
  if (extra.artistRoute) items.push({ label: "Go to artist", icon: "person", onClick: extra.artistRoute });
  if (extra.albumRoute || song.albumId) items.push({ label: "Go to album", icon: "album", onClick: extra.albumRoute ?? (() => nav.go({ name: "salbum", id: song.albumId! })) });
  items.push(
    { label: "Song info", icon: "info", onClick: () => openDialog({ kind: "songInfo", song }) },
    { label: "", divider: true },
    { label: "Share", icon: "share", submenu: () => [{ label: "Copy song link", icon: "link", onClick: () => copyLink(song) }] },
  );
  return items;
}

/** The menu for a whole list (album, playlist): queue it or add it to a playlist. */
export function listMenu(songs: Song[], extra: MenuItem[] = []): MenuItem[] {
  return [
    { label: "Add to queue", icon: "queue", onClick: () => { controls.addToQueue(songs); notices.set(`Added ${songs.length} songs to queue`); } },
    { label: "Add to playlist", icon: "playlistAdd", submenu: () => playlistItems(songs) },
    ...extra,
  ];
}

/** Plays a station of songs like [song] (similar songs on your server, then the artist and the genre). */
export async function startRadio(song: Song) {
  notices.set("Starting radio…");
  try {
    const songs = await radioFor(song);
    controls.play(songs, 0, { contextName: `${song.title} radio`, contextId: `radio:${song.id}` });
  } catch { notices.set("Couldn't start radio"); }
}

/** Copies a public link to the song (Navidrome sharing); falls back to "title - artist". */
async function copyLink(song: Song) {
  const url = await server.share(song.id, `${song.title} - ${song.artist ?? ""}`).catch(() => undefined);
  const text = url ?? `${song.title} - ${song.artist ?? ""}`;
  try {
    await navigator.clipboard.writeText(text);
    notices.set(url ? "Link copied to clipboard" : "Sharing is off on your server: copied the song's name instead");
  } catch { notices.set("Couldn't copy to the clipboard"); }
}

/** Pin and folder items for anything in Your Library ([key] is its library key). */
export function libraryItemMenu(key: string, opts: { folders?: boolean } = { folders: true }): MenuItem[] {
  const pinned = isPinned(key);
  const items: MenuItem[] = [{ label: pinned ? "Unpin" : "Pin", icon: "pin", onClick: async () => {
    try { notices.set(await togglePin(key)); } catch { notices.set("Couldn't save Your Library"); }
  } }];
  if (opts.folders !== false && !key.startsWith("folder:")) {
    const inside = folderOf(key);
    items.push({ label: "Move to folder", icon: "folder", submenu: () => [
      { label: "Create folder", icon: "plus", onClick: async () => {
        try { await createFolder("New Folder", key); notices.set("Moved to New Folder"); } catch { notices.set("Couldn't save Your Library"); }
      } },
      ...(layout.get().folders.length ? [{ label: "", divider: true } as MenuItem] : []),
      ...layout.get().folders.map((f): MenuItem => ({ label: f.name, icon: "folder", checked: inside?.id === f.id, onClick: async () => {
        try { await moveToFolder(key, f.id); notices.set(`Moved to ${f.name}`); } catch { notices.set("Couldn't save Your Library"); }
      } })),
    ] });
    if (inside) items.push({ label: `Remove from ${inside.name}`, icon: "close", onClick: async () => {
      try { await moveToFolder(key, null); notices.set(`Removed from ${inside.name}`); } catch { notices.set("Couldn't save Your Library"); }
    } });
  }
  return items;
}
