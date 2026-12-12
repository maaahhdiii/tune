// Spotify's playlist extras that Navidrome doesn't keep, stored by sync-api and shared with the phone:
// cover pictures, collaborative playlists, and how Your Library is arranged (pins and folders).
import { coverUrl, getSession, subsonic, sync, uploadSync } from "./api";
import { bumpPlaylists, server, type SPlaylist } from "./server";
import { Store } from "./store";
import { invalidate } from "./util";

// ---------------------------------------------------------------- covers and collaborative playlists

export interface Extras { covers: Record<string, string>; collaborative: Record<string, string> }
export const extras = new Store<Extras>({ covers: {}, collaborative: {} });

export async function loadExtras() {
  try { extras.set(await sync<Extras>("library/playlists/extras")); } catch { /* older server: no extras */ }
}

/** The playlist's picture: the one you chose, else Navidrome's mosaic of its songs. */
export function playlistCover(p: SPlaylist, size = 300): string | undefined {
  const own = extras.get().covers[p.id];
  if (own) return `${getSession()!.server}/sync/${own}`;
  return p.songCount ? coverUrl(p.coverArt, size) : undefined;
}

export const me = () => getSession()?.username ?? "";
export const isOwner = (p: SPlaylist) => !p.owner || p.owner === me();
export const isCollaborative = (p: SPlaylist) => !!extras.get().collaborative[p.id];
/** Whether you can add and remove songs: your own, or a collaborative one. */
export const canEdit = (p: SPlaylist) => isOwner(p) || isCollaborative(p);

function changed(id: string) { invalidate(`splaylist:${id}`); bumpPlaylists(); }

export async function addSongs(p: SPlaylist, ids: string[]) {
  if (isOwner(p)) await server.addToPlaylist(p.id, ids);
  else await sync(`library/playlists/${p.id}/songs`, { method: "POST", body: { add: ids } });
  changed(p.id);
}

/** Removes several songs at once ([index] in the playlist, and the song expected there). */
export async function removeSongs(p: SPlaylist, rows: { index: number; id: string }[]) {
  if (!rows.length) return;
  if (isOwner(p)) {
    const idx = [...new Set(rows.map((r) => r.index))].sort((a, b) => b - a).map(String);
    await subsonic("updatePlaylist", { playlistId: p.id, songIndexToRemove: idx });
  } else await sync(`library/playlists/${p.id}/songs`, { method: "POST", body: { remove: rows } });
  changed(p.id);
}

export async function editDetails(p: SPlaylist, name: string, description: string) {
  await subsonic("updatePlaylist", { playlistId: p.id, name, comment: description });
  changed(p.id);
}

export async function setPublic(p: SPlaylist, on: boolean) {
  await subsonic("updatePlaylist", { playlistId: p.id, public: on ? "true" : "false" });
  changed(p.id);
}

export async function setCollaborative(p: SPlaylist, on: boolean) {
  await sync(`library/playlists/${p.id}/collaborative`, { method: "PUT", body: { on } });
  await loadExtras();
  changed(p.id);
}

export async function setCover(id: string, jpeg: Uint8Array) {
  await uploadSync(`library/playlists/${id}/cover`, jpeg, "image/jpeg");
  await loadExtras();
  changed(id);
}

export async function removeCover(id: string) {
  await sync(`library/playlists/${id}/cover`, { method: "DELETE" });
  await loadExtras();
  changed(id);
}

/** Spotify's Duplicate: a copy you own, with the same songs, details and picture. Returns its id. */
export async function duplicate(p: SPlaylist): Promise<string | null> {
  const full = p.entry ? p : await server.playlist(p.id);
  const name = `${full.name} (copy)`;
  const res = await subsonic<any>("createPlaylist", { name, songId: (full.entry ?? []).map((s) => s.id) });
  const id: string | undefined = res.playlist?.id ?? (await server.playlists()).find((x) => x.name === name && isOwner(x))?.id;
  if (!id) return null;
  if (full.comment) await subsonic("updatePlaylist", { playlistId: id, comment: full.comment }).catch(() => {});
  if (extras.get().covers[p.id]) await uploadSync(`library/playlists/${id}/cover?copy_from=${encodeURIComponent(p.id)}`, new Uint8Array(), "image/jpeg").then(loadExtras, () => {});
  bumpPlaylists();
  return id;
}

/** A picture file shrunk to a square 640 px JPEG (center crop), like Spotify's. */
export async function squareJpeg(file: Blob, size = 640): Promise<Uint8Array> {
  const img = await createImageBitmap(file);
  const side = Math.min(img.width, img.height);
  const canvas = document.createElement("canvas");
  canvas.width = canvas.height = Math.min(size, side);
  canvas.getContext("2d")!.drawImage(img, (img.width - side) / 2, (img.height - side) / 2, side, side, 0, 0, canvas.width, canvas.height);
  const blob = await new Promise<Blob>((ok, fail) => canvas.toBlob((b) => (b ? ok(b) : fail(new Error("Couldn't read the picture"))), "image/jpeg", 0.86));
  return new Uint8Array(await blob.arrayBuffer());
}

// ---------------------------------------------------------------- Your Library: pins and folders

export interface Folder { id: string; name: string; items: string[] }
export interface Layout { pins: string[]; folders: Folder[] }
export const MAX_PINS = 4;
export const layout = new Store<Layout>({ pins: [], folders: [] });

export async function loadLayout() {
  try { layout.set(await sync<Layout>("library/layout")); } catch { /* keep what we have */ }
}

async function save(next: Layout) {
  const before = layout.get();
  layout.set(next);
  try { layout.set(await sync<Layout>("library/layout", { method: "PUT", body: next })); }
  catch (e) { layout.set(before); throw e; }
}

export const folderKey = (id: string) => `folder:${id}`;
export const isPinned = (key: string) => layout.get().pins.includes(key);
export const folderOf = (key: string) => layout.get().folders.find((f) => f.items.includes(key)) ?? null;

export async function togglePin(key: string): Promise<string> {
  const l = layout.get();
  if (l.pins.includes(key)) { await save({ ...l, pins: l.pins.filter((k) => k !== key) }); return "Unpinned"; }
  if (l.pins.length >= MAX_PINS) return `You can pin up to ${MAX_PINS} things`;
  await save({ ...l, pins: [...l.pins, key] });
  return "Pinned";
}

export async function createFolder(name = "New Folder", withKey?: string): Promise<string> {
  const id = Math.random().toString(36).slice(2, 10);
  const l = layout.get();
  const folders = l.folders.map((f) => ({ ...f, items: f.items.filter((k) => k !== withKey) }));
  await save({ ...l, folders: [...folders, { id, name, items: withKey ? [withKey] : [] }] });
  return id;
}

export async function renameFolder(id: string, name: string) {
  const l = layout.get();
  await save({ ...l, folders: l.folders.map((f) => (f.id === id ? { ...f, name: name.trim() || f.name } : f)) });
}

/** Deletes the folder; what was in it goes back to the top of Your Library. */
export async function deleteFolder(id: string) {
  const l = layout.get();
  await save({ pins: l.pins.filter((k) => k !== folderKey(id)), folders: l.folders.filter((f) => f.id !== id) });
}

/** Moves [key] into folder [id], or out of any folder when [id] is null. */
export async function moveToFolder(key: string, id: string | null) {
  const l = layout.get();
  await save({ ...l, folders: l.folders.map((f) => ({ ...f, items: f.id === id ? [...f.items.filter((k) => k !== key), key] : f.items.filter((k) => k !== key) })) });
}
