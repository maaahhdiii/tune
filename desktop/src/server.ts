// What's on your own server (Navidrome, through the Subsonic API): new albums, genres, Tune playlists, lyrics.
// The rest of the app shows Spotify-side tracks (SpTrack), so server songs are wrapped the same way.
import { coverUrl, subsonic, sync, type SpTrack, type Song } from "./api";
import { Store } from "./store";

export interface SAlbum {
  id: string; name: string; artist?: string; artistId?: string; coverArt?: string; songCount?: number;
  duration?: number; year?: number; genre?: string; created?: string; starred?: string; song?: SSong[];
}
export interface SSong {
  id: string; title: string; artist?: string; artistId?: string; album?: string; albumId?: string;
  coverArt?: string; duration?: number; track?: number; genre?: string;
  // getSong also gives these (Song info)
  year?: number; suffix?: string; bitRate?: number; size?: number; playCount?: number; discNumber?: number;
  path?: string; samplingRate?: number; bitDepth?: number;
}
export interface SPlaylist { id: string; name: string; owner?: string; songCount?: number; duration?: number; coverArt?: string; comment?: string; changed?: string; public?: boolean; entry?: SSong[] }
export interface SGenre { value: string; songCount: number; albumCount: number }
export interface LyricLine { start?: number; value: string }
export interface Lyrics { synced: boolean; line: LyricLine[]; source?: "embedded" | "lrclib" | "none"; instrumental?: boolean }

export const toSong = (s: SSong): Song => ({
  id: s.id, title: s.title, artist: s.artist, artistId: s.artistId, album: s.album, albumId: s.albumId,
  coverArt: s.coverArt, duration: s.duration, genre: s.genre,
});

/** A server song in the shape the track list shows (always playable: it's on your server). */
export const trackOf = (s: SSong): SpTrack => ({
  spotifyId: `local:${s.id}`, title: s.title, artists: s.artist ? [s.artist] : [], album: s.album,
  durationMs: s.duration ? s.duration * 1000 : undefined, image: coverUrl(s.coverArt, 120), playable: true,
  local: { id: s.id, title: s.title, artist: s.artist, album: s.album, albumId: s.albumId, artistId: s.artistId, coverArt: s.coverArt, duration: s.duration },
});

/** "Single" for one to three songs, like Spotify's release types. */
export const releaseType = (a: SAlbum) => (a.songCount ?? 0) > 0 && (a.songCount ?? 0) <= 3 ? "Single" : "Album";

export const server = {
  newest: async (size = 40) => (await subsonic<any>("getAlbumList2", { type: "newest", size })).albumList2?.album as SAlbum[] ?? [],
  album: async (id: string) => (await subsonic<any>("getAlbum", { id })).album as SAlbum,
  genres: async () => ((await subsonic<any>("getGenres")).genres?.genre as SGenre[] ?? [])
    .filter((g) => g.value && g.songCount > 0).sort((a, b) => b.songCount - a.songCount),
  genreAlbums: async (genre: string, size = 60) =>
    (await subsonic<any>("getAlbumList2", { type: "byGenre", genre, size })).albumList2?.album as SAlbum[] ?? [],
  genreSongs: async (genre: string, size = 30) =>
    (await subsonic<any>("getRandomSongs", { genre, size })).randomSongs?.song as SSong[] ?? [],
  playlists: async () => (await subsonic<any>("getPlaylists")).playlists?.playlist as SPlaylist[] ?? [],
  playlist: async (id: string) => (await subsonic<any>("getPlaylist", { id })).playlist as SPlaylist,
  createPlaylist: async (name: string) => (await subsonic<any>("createPlaylist", { name })).playlist as SPlaylist | undefined,
  renamePlaylist: (id: string, name: string) => subsonic("updatePlaylist", { playlistId: id, name }),
  deletePlaylist: (id: string) => subsonic("deletePlaylist", { id }),
  addToPlaylist: async (id: string, songIds: string[]) => {
    // the Subsonic API repeats the parameter for each song; one call per song keeps the URL builder simple
    for (const s of songIds) await subsonic("updatePlaylist", { playlistId: id, songIdToAdd: s });
  },
  removeFromPlaylist: (id: string, index: number) => subsonic("updatePlaylist", { playlistId: id, songIndexToRemove: index }),
  /** Replaces the playlist's songs, in this order (how reordering is saved). */
  setPlaylistSongs: (id: string, songIds: string[]) => subsonic("createPlaylist", { playlistId: id, songId: songIds }),
  song: async (id: string) => (await subsonic<any>("getSong", { id })).song as SSong,
  similar: async (id: string, count = 60) => (await subsonic<any>("getSimilarSongs", { id, count })).similarSongs?.song as SSong[] ?? [],
  artistAlbums: async (id: string) => (await subsonic<any>("getArtist", { id })).artist?.album as SAlbum[] ?? [],
  /** A public link to the song (needs sharing switched on in Navidrome). */
  share: async (id: string, description?: string) =>
    (await subsonic<any>("createShare", { id, description })).shares?.share?.[0]?.url as string | undefined,
  starAlbum: (id: string, on: boolean) => subsonic(on ? "star" : "unstar", { albumId: id }),
  /** The file's own lyrics, else LRCLIB's (sync-api looks them up and keeps them); Navidrome alone if sync-api can't answer. */
  lyrics: async (id: string): Promise<Lyrics | null> => {
    try {
      const r = await sync<Lyrics>(`library/lyrics/${encodeURIComponent(id)}`);
      if (r && (r.line?.length || r.instrumental)) return r;
      if (r) return null;
    } catch { /* older server: ask Navidrome */ }
    try {
      const list = (await subsonic<any>("getLyricsBySongId", { id })).lyricsList?.structuredLyrics as Lyrics[] | undefined;
      const best = list?.find((l) => l.synced && l.line?.length) ?? list?.find((l) => l.line?.length);
      return best ? { synced: !!best.synced, line: best.line } : null;
    } catch { return null; }
  },
};

/** Bumped when your server playlists change, so Your Library reloads them. */
export const playlistsVersion = new Store(0);
export const bumpPlaylists = () => playlistsVersion.update((n) => n + 1);

/** Creates "My Playlist #N" like Spotify and returns its id. */
export async function newPlaylist(): Promise<string | null> {
  const existing = await server.playlists().catch(() => [] as SPlaylist[]);
  let n = existing.length + 1;
  const names = new Set(existing.map((p) => p.name));
  while (names.has(`My Playlist #${n}`)) n++;
  const created = await server.createPlaylist(`My Playlist #${n}`);
  bumpPlaylists();
  if (created?.id) return created.id;
  const again = await server.playlists().catch(() => [] as SPlaylist[]);
  return again.find((p) => p.name === `My Playlist #${n}`)?.id ?? null;
}

const shuffle = <T,>(a: T[]) => { const b = [...a]; for (let i = b.length - 1; i > 0; i--) { const j = Math.floor(Math.random() * (i + 1)); [b[i], b[j]] = [b[j], b[i]]; } return b; };

/** Song radio, like the phone: similar songs, topped up with the artist's albums and the genre. */
export async function radioFor(song: Song): Promise<Song[]> {
  const similar = await server.similar(song.id, 60).catch(() => [] as SSong[]);
  let more: SSong[] = similar;
  if (similar.length < 10) {
    const info = await server.song(song.id).catch(() => null);
    const [byArtist, byGenre] = await Promise.all([
      song.artistId ? server.artistAlbums(song.artistId).then(async (albums) =>
        (await Promise.all(shuffle(albums).slice(0, 4).map((a) => server.album(a.id).then((x) => x.song ?? []).catch(() => [] as SSong[])))).flat()
      ).catch(() => [] as SSong[]) : Promise.resolve([] as SSong[]),
      info?.genre ? server.genreSongs(info.genre, 40).catch(() => [] as SSong[]) : Promise.resolve([] as SSong[]),
    ]);
    const seen = new Set<string>();
    more = shuffle([...similar, ...shuffle(byArtist).slice(0, 20), ...byGenre]).filter((s) => !seen.has(s.id) && !!seen.add(s.id));
  }
  return [song, ...more.filter((s) => s.id !== song.id).map(toSong)].slice(0, 60);
}
