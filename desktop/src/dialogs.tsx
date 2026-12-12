// Spotify's pop-up dialogs: song info (credits), the keyboard shortcuts list and a playlist's Edit details.
import { useEffect, useRef, useState } from "react";
import { artOf, type Song } from "./api";
import { Icon } from "./icons";
import { notices } from "./connect";
import { editDetails, extras, playlistCover, removeCover, setCover, squareJpeg } from "./playlists";
import { server, type SPlaylist, type SSong } from "./server";
import { Store, useStore } from "./store";
import { formatTime } from "./util";

export type Dialog = { kind: "songInfo"; song: Song } | { kind: "shortcuts" } | { kind: "editPlaylist"; playlist: SPlaylist };
const open = new Store<Dialog | null>(null);
export const openDialog = (d: Dialog) => open.set(d);
export const closeDialog = () => open.set(null);

/** Spotify's desktop shortcuts that Tune supports (Ctrl is Cmd on a Mac). */
export const SHORTCUTS: [string, string][] = [
  ["Play / pause", "Space"],
  ["Next song", "Ctrl + →"],
  ["Previous song", "Ctrl + ←"],
  ["Seek forward 5 s", "Shift + →"],
  ["Seek backward 5 s", "Shift + ←"],
  ["Volume up", "Ctrl + ↑"],
  ["Volume down", "Ctrl + ↓"],
  ["Mute / unmute", "Ctrl + Shift + ↓"],
  ["Shuffle", "Ctrl + S"],
  ["Repeat", "Ctrl + R"],
  ["Like the song playing", "Alt + Shift + B"],
  ["Search", "Ctrl + K  or  Ctrl + L"],
  ["New playlist", "Ctrl + N"],
  ["Lyrics", "Ctrl + Shift + L"],
  ["Queue", "Ctrl + Alt + Q"],
  ["Go back / forward", "Alt + ←  /  Alt + →"],
  ["Settings", "Ctrl + ,"],
  ["Keyboard shortcuts", "Ctrl + /"],
];

export function Dialogs() {
  const d = useStore(open);
  useEffect(() => {
    if (!d) return;
    const key = (e: KeyboardEvent) => { if (e.key === "Escape") closeDialog(); };
    window.addEventListener("keydown", key);
    return () => window.removeEventListener("keydown", key);
  }, [d]);
  if (!d) return null;
  return (
    <div className="dialog-back" onMouseDown={(e) => { if (e.target === e.currentTarget) closeDialog(); }}>
      <div className={"dialog" + (d.kind === "editPlaylist" ? " wide" : "")} role="dialog">
        <button className="icon-btn dialog-close" onClick={closeDialog} aria-label="Close"><Icon name="close" size={20} /></button>
        {d.kind === "songInfo" ? <SongInfo song={d.song} /> : d.kind === "editPlaylist" ? <EditPlaylist p={d.playlist} /> : <Shortcuts />}
      </div>
    </div>
  );
}

function SongInfo({ song }: { song: Song }) {
  const [info, setInfo] = useState<SSong | null>(null);
  const [failed, setFailed] = useState(false);
  useEffect(() => { server.song(song.id).then(setInfo, () => setFailed(true)); }, [song.id]);
  const rows: [string, string | number | undefined][] = info ? [
    ["Title", info.title], ["Artist", info.artist], ["Album", info.album], ["Year", info.year || undefined],
    ["Genre", info.genre], ["Track", info.track ? (info.discNumber ? `${info.discNumber}-${info.track}` : info.track) : undefined],
    ["Duration", info.duration ? formatTime(info.duration * 1000) : undefined],
    ["Format", [info.suffix?.toUpperCase(), info.bitRate ? `${info.bitRate} kbps` : "", info.samplingRate ? `${info.samplingRate / 1000} kHz` : "",
      info.bitDepth ? `${info.bitDepth}-bit` : ""].filter(Boolean).join(" · ") || undefined],
    ["Size", info.size ? `${(info.size / 1024 / 1024).toFixed(1)} MB` : undefined],
    ["Plays", info.playCount ?? 0],
  ] : [];
  return (
    <>
      <div className="dialog-head">
        <img src={artOf(song, 160)} alt="" className="dialog-art" />
        <div><h2>{song.title}</h2><span className="muted">{song.artist}</span></div>
      </div>
      {failed && <p className="muted">Couldn't load the details from your server.</p>}
      {!info && !failed && <div className="spinner small" />}
      {info && <dl className="info-list">{rows.filter(([, v]) => v !== undefined && v !== "").map(([k, v]) => (
        <div key={k}><dt>{k}</dt><dd>{v}</dd></div>
      ))}</dl>}
    </>
  );
}

function Shortcuts() {
  return (
    <>
      <h2>Keyboard shortcuts</h2>
      <dl className="info-list shortcuts">{SHORTCUTS.map(([what, keys]) => (
        <div key={what}><dt>{what}</dt><dd>{keys.split("  ").map((k, i) => (k === "or" || k === "/" ? <span key={i} className="muted small">{k}</span> : <kbd key={i}>{k}</kbd>))}</dd></div>
      ))}</dl>
    </>
  );
}

function EditPlaylist({ p }: { p: SPlaylist }) {
  const [name, setName] = useState(p.name);
  const [desc, setDesc] = useState(p.comment ?? "");
  const [picture, setPicture] = useState<{ bytes: Uint8Array; url: string } | "remove" | null>(null);
  const [busy, setBusy] = useState(false);
  const file = useRef<HTMLInputElement>(null);
  const current = picture === "remove" ? undefined : picture ? picture.url : playlistCover(p, 300);
  useEffect(() => () => { if (picture && picture !== "remove") URL.revokeObjectURL(picture.url); }, [picture]);
  async function choose(f: File | undefined) {
    if (!f) return;
    try {
      const bytes = await squareJpeg(f);
      setPicture({ bytes, url: URL.createObjectURL(new Blob([bytes as BlobPart], { type: "image/jpeg" })) });
    } catch { notices.set("Couldn't read that picture"); }
  }
  async function save() {
    if (!name.trim()) return;
    setBusy(true);
    try {
      if (name.trim() !== p.name || desc !== (p.comment ?? "")) await editDetails(p, name.trim(), desc.trim());
      if (picture === "remove") await removeCover(p.id);
      else if (picture) await setCover(p.id, picture.bytes);
      closeDialog();
    } catch (e) { notices.set((e as Error).message || "Couldn't save the changes"); }
    setBusy(false);
  }
  return (
    <>
      <h2>Edit details</h2>
      <div className="edit-pl">
        <div className="edit-art" onClick={() => file.current?.click()} title="Choose photo">
          {current ? <img src={current} alt="" /> : <Icon name="music" size={64} />}
          <span className="edit-art-hover"><Icon name="edit" size={40} /><span>Choose photo</span></span>
        </div>
        <div className="edit-fields">
          <label className="field"><span>Name</span><input value={name} maxLength={100} onChange={(e) => setName(e.target.value)} placeholder="Add a name" autoFocus /></label>
          <label className="field grow"><span>Description</span><textarea value={desc} maxLength={300} onChange={(e) => setDesc(e.target.value)} placeholder="Add an optional description" /></label>
        </div>
      </div>
      <input ref={file} type="file" accept="image/jpeg,image/png,image/webp" hidden onChange={(e) => choose(e.target.files?.[0])} />
      <div className="edit-foot">
        {(picture ? picture !== "remove" : !!extras.get().covers[p.id])
          ? <button className="link-btn small" onClick={() => setPicture("remove")}>Remove photo</button> : <span />}
        <button className="save-btn" disabled={busy || !name.trim()} onClick={save}>{busy ? "Saving…" : "Save"}</button>
      </div>
      <p className="muted small edit-note">By choosing a picture you confirm you have the right to use it. Pictures are kept on your server.</p>
    </>
  );
}
