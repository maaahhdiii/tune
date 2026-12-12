// Following artists and hiding songs (stored on the server: /library/artists/{id}/follow, /library/hidden).
import { sync, type Song } from "./api";
import { notices } from "./connect";
import { hidden, withoutHidden } from "./hidden";
import { Store } from "./store";

export { hidden, withoutHidden };
import { invalidate } from "./util";

/** Changes when you follow or unfollow someone (Your Library and Home reload their artists). */
export const artistsVersion = new Store(0);

export async function loadHidden() {
  try {
    const r = await sync<{ songs: { id: string }[] }>("library/hidden");
    hidden.set(new Set(r.songs.map((s) => s.id)));
  } catch { /* older server: nothing hidden */ }
}

export async function setHidden(song: Song, on: boolean) {
  const before = hidden.get();
  const next = new Set(before);
  if (on) next.add(song.id); else next.delete(song.id);
  hidden.set(next);
  try {
    if (on) await sync(`library/hidden/${encodeURIComponent(song.id)}`, { method: "PUT", body: { title: song.title, artist: song.artist } });
    else await sync(`library/hidden/${encodeURIComponent(song.id)}`, { method: "DELETE" });
    notices.set(on ? "Hidden: this song won't play in your lists" : "Song unhidden");
  } catch (e) {
    hidden.set(before);
    notices.set((e as Error).message);
  }
}

export async function setFollowed(artistId: string, name: string, on: boolean): Promise<boolean> {
  try {
    await sync(`library/artists/${encodeURIComponent(artistId)}/follow`, { method: "PUT", body: { on } });
    invalidate("lib:artists"); invalidate("home"); invalidate(`artist:${artistId}`);
    artistsVersion.update((n) => n + 1);
    notices.set(on ? `Following ${name}` : `Unfollowed ${name}`);
    return true;
  } catch (e) {
    notices.set((e as Error).message);
    return false;
  }
}
