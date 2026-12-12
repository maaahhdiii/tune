// Development only (not packaged): runs the built page against a fake local server with sample data and a
// pretend phone on Tune Connect, and saves screenshots. Usage: electron electron/shot.cjs <output folder>
const { app, BrowserWindow, ipcMain } = require("electron");
const crypto = require("node:crypto");
const fs = require("node:fs");
const http = require("node:http");
const path = require("node:path");

const OUT = process.argv[2] || path.join(__dirname, "..", "shots");
fs.mkdirSync(OUT, { recursive: true });
app.setPath("userData", path.join(OUT, "profile"));

const COLORS = ["#e13300", "#1e3264", "#8d67ab", "#148a08", "#bc5900", "#e8115b", "#477d95", "#503750", "#0d73ec", "#ba5d07"];
const art = (i, label) => "data:image/svg+xml;utf8," + encodeURIComponent(
  `<svg xmlns='http://www.w3.org/2000/svg' width='300' height='300'><rect width='300' height='300' fill='${COLORS[i % COLORS.length]}'/>` +
  `<text x='20' y='270' font-family='Segoe UI' font-weight='800' font-size='44' fill='white'>${label}</text></svg>`);
const NAMES = ["Fun Road Trip Mix", "Supernatural vibes", "Of All Times Favourite", "Feel Good Happy Mix", "Daily Mix 2", "Chill evenings", "Workout", "Arabic nights"];
const SONGS = [["Stargazing", "Myles Smith", "My Mess, My Heart"], ["The Middle", "Zedd, Maren Morris, Grey", "The Middle"], ["Love Me Not", "Ravyn Lenae", "Love Me Not"],
  ["Chandelier", "Will Paquin", "Chandelier"], ["Mark on Me", "&TEAM", "Mark on Me"], ["Let's Get It Started", "Måneskin", "Rush!"], ["Disappear", "BuzzCakes", "Disappear"], ["Rocketship", "Llunr", "Rocketship"]];
const track = (i) => {
  const [title, artist, album] = SONGS[i % SONGS.length];
  const playable = i % 7 !== 6;
  return { spotifyId: "t" + i, title, artists: artist.split(", "), album, spotifyAlbumId: "al" + (i % 4), durationMs: 150000 + i * 7000,
    image: art(i, title.slice(0, 2)), playable, artistIds: ["ar" + (i % 3)], state: playable ? "in_library" : "missing",
    local: playable ? { id: "s" + i, title, artist, album, albumId: "lal" + i, coverArt: "c" + i, duration: 150 + i * 7 } : null };
};
const tracks = (n) => Array.from({ length: n }, (_, i) => track(i));
const playlists = NAMES.map((n, i) => ({ spotifyId: "pl" + i, name: n, owner: i % 2 ? "Elizabeth" : "Pandaa", image: art(i, n.slice(0, 3)), total: 30 + i, playable: 25 }));
const albums = ["Rush!", "The Middle", "Stargazing", "Disappear"].map((n, i) => ({ spotifyId: "al" + i, name: n, artists: ["Måneskin"], image: art(i + 3, n.slice(0, 3)), year: "2023", totalTracks: 12 }));
const artists = ["Måneskin", "Billie Eilish", "Ado"].map((n, i) => ({ spotifyId: "ar" + i, name: n, image: art(i + 5, n.slice(0, 2)) }));

// the instrument mixer: a song that isn't split, then is being split, then is ready (real test stems)
const STEM_DIR = process.env.TUNE_STEMS_DIR || "D:/tune-build/stem-test/out/stems";
const stemFix = { splitAt: 0, presets: [{ name: "Karaoke", settings: null }, { name: "Drums practice", settings: null }] };
function stemManifest() {
  try { return { ...JSON.parse(fs.readFileSync(path.join(STEM_DIR, "manifest.json"), "utf8")), hash: "a".repeat(64) }; } catch { return null; }
}
function stemBytes(url) {
  const m = /\/sync\/stems\/file\/[0-9a-f]{64}\/([a-z]+_\d+)\.opus$/.exec(new URL(url).pathname);
  return m ? new Uint8Array(fs.readFileSync(path.join(STEM_DIR, m[1] + ".ogg"))) : null;
}
function stemFixture(p, method) {
  const worker = { online: true, model: "htdemucs_6s", seenAt: new Date().toISOString(), threads: 2, memLimitMb: 1280, peakMb: 958, secondsPerMinute: 210, blocked: null, waiting: null };
  if (p === "/sync/stems/status") return { enabled: true, available: true, reason: null, stems: ["vocals", "drums", "bass", "guitar", "piano", "other"], queued: 0, processing: stemFix.splitAt ? 1 : 0, worker };
  if (p.startsWith("/sync/stems/song/")) {
    if (method === "POST" && !stemFix.splitAt) stemFix.splitAt = Date.now();
    if (!stemFix.splitAt) return { state: "none", available: true, reason: null };
    if (Date.now() - stemFix.splitAt < 4000) return { state: "processing", progress: 0.42, message: "Splitting", available: true };
    const man = stemManifest();
    return { state: "completed", hash: man.hash, manifest: man, progress: 1, available: true };
  }
  if (p.startsWith("/sync/stems/mix/")) return { saved: method === "PUT", settings: null };
  if (p.startsWith("/sync/stems/presets")) return { presets: stemFix.presets };
  if (p === "/sync/stems/cache") return { sets: [{ hash: "a".repeat(64), model: "htdemucs_6s", bytes: 16_400_000, songs: ["s1"], title: "One Point Perspective", artist: "Arctic Monkeys", createdAt: new Date().toISOString(), usedAt: new Date().toISOString() }], bytes: 16_400_000, diskFree: 39.6e9 };
  return undefined;
}

function fixture(url, method = "GET") {
  const u = new URL(url);
  const p = u.pathname;
  if (p.startsWith("/sync/stems/")) { const r = stemFixture(p, method); if (r !== undefined) return JSON.stringify(r); }
  const sub = (body) => JSON.stringify({ "subsonic-response": { status: "ok", ...body } });
  if (p.startsWith("/rest/ping")) return sub({});
  if (p.startsWith("/rest/getStarred2")) return sub({ starred2: { song: [{ id: "s0" }] } });
  const H = 3600_000;
  const salbum = (i) => ({ id: "lal" + i, name: ["Don't Forget Where You Came From", "My Only Vice", "Rush!", "The Slip", "Daylight", "Death of a Bachelor"][i % 6],
    artist: ["Imagine Dragons, Lil Baby", "Justice, The Weeknd", "Måneskin", "Nine Inch Nails", "David Kushner", "Panic! At The Disco"][i % 6],
    coverArt: "c" + i, songCount: i % 3 === 0 ? 1 : 10, year: 2025, created: new Date(Date.now() - [13 * H, 48 * H, 5 * 24 * H, 9 * 24 * H, 20 * 24 * H, 40 * 24 * H][i % 6]).toISOString() });
  const ssong = (i) => ({ id: "s" + i, title: SONGS[i % 8][0], artist: SONGS[i % 8][1], album: SONGS[i % 8][2], albumId: "lal" + i, coverArt: "c" + i, duration: 150 + i * 7 });
  if (p.startsWith("/rest/getAlbumList2")) return sub({ albumList2: { album: Array.from({ length: u.searchParams.get("type") === "byGenre" ? 8 : 6 }, (_, i) => salbum(i)) } });
  if (p.startsWith("/rest/getGenres")) return sub({ genres: { genre: ["Rock", "Pop", "Hip-Hop", "Alternative Metal", "Electronic", "Indie", "R&B", "Jazz", "Soundtrack", "K-Pop", "Arabic", "Classical"].map((v, i) => ({ value: v, songCount: 200 - i * 10, albumCount: 20 })) } });
  if (p.startsWith("/rest/getPlaylists")) return sub({ playlists: { playlist: [{ id: "tp1", name: "Late night drive", owner: "pandaa", songCount: 12, coverArt: "c2" }, { id: "tp2", name: "My Playlist #2", owner: "pandaa", songCount: 0 }] } });
  if (p.startsWith("/rest/getPlaylist")) return sub({ playlist: { id: "tp1", name: "Late night drive", owner: "pandaa", public: true, comment: "Windows down, city lights, nobody on the road.", songCount: 8, duration: 1500, coverArt: "c2", entry: Array.from({ length: 8 }, (_, i) => ssong(i)) } });
  if (p.startsWith("/rest/getAlbum")) return sub({ album: { ...salbum(3), song: Array.from({ length: 10 }, (_, i) => ssong(i)) } });
  if (p.startsWith("/rest/getRandomSongs")) return sub({ randomSongs: { song: Array.from({ length: 12 }, (_, i) => ssong(i)) } });
  if (p.startsWith("/rest/getLyricsBySongId")) return sub({ lyricsList: { structuredLyrics: [{ synced: true, line: ["I was looking at the stars", "Thinking how they burn so far", "Could you be my stargazing", "Every night we're stargazing", "Out here where the lights are low", "Tell me you won't let me go", "Could you be my stargazing"].map((value, i) => ({ start: i * 12000 + 60000, value })) }] } });
  if (p.startsWith("/rest/getSong")) return sub({ song: { ...ssong(2), year: 2023, genre: "Rock", suffix: "flac", bitRate: 912, samplingRate: 44100, bitDepth: 16, size: 31457280, playCount: 14, discNumber: 1, track: 3 } });
  if (p.startsWith("/rest/")) return sub({});
  if (p === "/sync/auth/token" || p === "/sync/auth/refresh") return JSON.stringify({ accessToken: "a.b.c", refreshToken: "r", expiresIn: 900, admin: true });
  if (p === "/sync/library/playlists/extras") return JSON.stringify({ covers: {}, collaborative: { tp1: "pandaa" } });
  if (p === "/sync/library/layout") return JSON.stringify({ pins: ["sp:playlist:pl1"], folders: [{ id: "f1", name: "Road trips", items: ["sp:playlist:pl2", "sp:playlist:pl3"] }] });
  const msongs = (n, o = 0) => Array.from({ length: n }, (_, i) => ssong(i + o));
  if (p === "/sync/library/mixes") return JSON.stringify({ day: "2026-12-11", mixes: [
    { id: "daily:1", title: "Daily Mix 1", kind: "daily", genre: "Rock", subtitle: "Måneskin, Nine Inch Nails, Ado and more", songs: msongs(12) },
    { id: "daily:2", title: "Daily Mix 2", kind: "daily", genre: "Pop", subtitle: "Myles Smith, Ravyn Lenae and more", songs: msongs(10, 2) },
    { id: "discover", title: "Discover Weekly", kind: "discover", subtitle: "New to you, picked for you every Monday", songs: msongs(10, 4) },
    { id: "radar", title: "Release Radar", kind: "radar", subtitle: "The newest music on your server, every Friday", songs: msongs(8, 1) },
    { id: "repeat", title: "On Repeat", kind: "repeat", subtitle: "Songs you can't stop playing", songs: msongs(8, 3) }] });
  if (p === "/sync/library/stats") return JSON.stringify({ range: "month", minutes: 2140, plays: 612, songs: 233, artists: 71, days: 26, since: "2026-11-13T10:00:00Z",
    topSongs: msongs(10).map((s, i) => ({ ...s, plays: 40 - i * 3, minutes: 120 - i * 9 })),
    topArtists: ["Måneskin", "Ado", "Nine Inch Nails", "Myles Smith", "Ravyn Lenae"].map((name, i) => ({ name, artistId: "a" + i, coverArt: "c" + (i + 2), plays: 90 - i * 12, minutes: 300 - i * 40 })),
    topGenres: [["Rock", 820], ["Pop", 540], ["J-Pop", 300], ["Electronic", 190], ["Jazz", 80]].map(([name, minutes]) => ({ name, minutes, plays: minutes / 3 })),
    byHour: [5, 2, 0, 0, 0, 0, 3, 20, 45, 30, 22, 25, 40, 35, 28, 30, 44, 60, 82, 95, 110, 70, 40, 15] });
  if (p === "/sync/library/prompt-playlist") return JSON.stringify({ title: "Chill 90s rock for a rainy night", understood: ["mood: chill, rain", "genres: Rock", "years: 1990–1999"], songs: msongs(14) });
  const ago = (min) => new Date(Date.now() - min * 60000).toISOString();
  const ST = ["missing", "missing", "unavailable", "queued", "downloading", "needs_review", "failed", "missing"];
  const mtrack = (i, state) => ({ spotifyId: "m" + i, title: SONGS[i % 8][0], artists: [SONGS[i % 8][1]], album: SONGS[i % 8][2], image: null,
    liked: i % 3 === 0, state: state || ST[i % 8], detail: (state || ST[i % 8]) === "unavailable" ? "Neither Soulseek nor YouTube had a close enough match." : null,
    playable: false, candidates: (state || ST[i % 8]) === "needs_review" ? [{ song_id: "s1", title: SONGS[i % 8][0] + " (Live)", artist: SONGS[i % 8][1], album: "Live at Wembley", score: 0.82 }] : [] });
  if (p === "/sync/missing/summary") return JSON.stringify({ tracks: 10197, states: { in_library: 817, needs_review: 5, missing: 9370, queued: 1, downloading: 1, unavailable: 3 }, matched: 817, missing: 9375, duplicates: 18, librarySongs: 714, missingAlbums: 6060 });
  if (p === "/sync/missing/tracks") {
    const st = u.searchParams.get("state");
    return JSON.stringify({ total: st ? 5 : 9375, items: Array.from({ length: st ? 5 : 24 }, (_, i) => mtrack(i, st)) });
  }
  if (p === "/sync/missing/albums") return JSON.stringify({ total: 6060, items: Array.from({ length: 16 }, (_, i) => ({ key: "al" + i, artist: SONGS[i % 8][1], album: SONGS[i % 8][2], image: null, tracks: 12, missing: 12 - (i % 5), liked: i % 4, states: { missing: 10 - (i % 5), in_library: i % 5, queued: i % 2 }, state: "missing", spotifyAlbumId: "spal" + i })) });
  if (p === "/sync/missing/artists") return JSON.stringify({ total: 2400, items: Array.from({ length: 12 }, (_, i) => ({ key: "ar" + i, artist: SONGS[i % 8][1], image: null, tracks: 30 - i, missing: 20 - i, liked: i % 3, albumCount: 1 + (i % 4), states: { missing: 20 - i }, state: "missing" })) });
  if (p === "/sync/songs/summary") return JSON.stringify({ counts: { done: 686, cancelled: 7797, not_found: 5, downloading: 1, queued: 2 }, auto: false, perHour: 80, startedLastHour: 3, order: ["soulseek", "youtube"], enabled: ["soulseek", "youtube"], soulseekPrefer: "mp3", soulseek: { configured: true, connected: true, loggedIn: true }, freeGb: 39.6, youtubePaused: false });
  if (p === "/sync/songs/jobs") {
    const st = u.searchParams.get("status");
    const n = { downloading: 1, queued: 2, searching: 0, done: 8, not_found: 3, failed: 1, cancelled: 6 }[st] ?? 0;
    return JSON.stringify(Array.from({ length: n }, (_, i) => ({ id: 100 + i + st.length * 10, spotifyId: "m" + i, title: SONGS[(i + st.length) % 8][0], artists: [SONGS[(i + st.length) % 8][1]],
      album: SONGS[(i + st.length) % 8][2], status: st, source: i % 2 ? "youtube" : "soulseek", sources: ["soulseek", "youtube"],
      message: st === "downloading" ? "Downloading from Soulseek (MP3, from plaidcoast11)." : st === "not_found" ? "No close match on Soulseek or YouTube." : null,
      progress: st === "downloading" ? 0.63 : null, tried: st === "not_found" ? [{ source: "soulseek", result: "no_match" }, { source: "youtube", result: "no_match" }] : [],
      format: st === "done" ? (i % 2 ? "m4a" : "mp3") : null, origin: "manual", updatedAt: ago(3 + i * 17) })));
  }
  if (p === "/sync/status") return JSON.stringify({ connected: true, account: { name: "pandaa" }, running: false, next_run: new Date(Date.now() + 2 * 3600000).toISOString(), counts: { playlists: 40, tracks: 10197, liked: 527 }, last_run: { status: "ok", started_at: ago(52), finished_at: ago(48) } });
  if (p === "/sync/settings") return JSON.stringify({ syncIntervalHours: 6, nextSync: null, songsAuto: false, songsPerHour: 80, songSources: ["soulseek", "youtube"], songSourcesEnabled: ["soulseek", "youtube"], soulseekPrefer: "mp3" });
  if (p === "/sync/library/imports") return JSON.stringify([{ id: 3, file_name: "Spotify Account Data.zip", format: "spotify-export", playlists: 12, tracks: 640, imported_at: ago(60 * 26) }, { id: 2, file_name: "road trip.csv", format: "exportify", playlists: 1, tracks: 48, imported_at: ago(60 * 24 * 5) }]);
  if (p === "/sync/library/hidden") return JSON.stringify({ songs: [{ id: "s3", title: "Chandelier", artist: "Will Paquin" }] });
  if (p === "/sync/library/loudness/summary") return JSON.stringify({ total: 500, measured: 132 });
  if (p === "/sync/library/loudness") return JSON.stringify({ gains: {}, target: -14 });
  if (p === "/sync/library/home") return JSON.stringify({ recentlyPlayed: tracks(6), playlists, albums, artists, liked: { total: 527, playable: 480 } });
  if (p === "/sync/library/spotify/playlists") return JSON.stringify(playlists);
  if (p === "/sync/library/spotify/albums") return JSON.stringify(albums);
  if (p === "/sync/library/spotify/artists") return JSON.stringify(artists);
  if (p === "/sync/library/spotify/liked") return JSON.stringify({ total: 24, playable: 21, items: u.searchParams.get("offset") === "0" ? tracks(24) : [] });
  if (p.startsWith("/sync/library/spotify/playlists/")) return JSON.stringify({ ...playlists[0], name: "ADO PLAYLIST", owner: "Deadlynx", source: "catalog", tracks: tracks(20) });
  if (p.startsWith("/sync/library/spotify/albums/")) return JSON.stringify({ ...albums[0], tracks: tracks(10) });
  if (p.startsWith("/sync/library/spotify/artists/")) return JSON.stringify({ ...artists[0], tracks: tracks(10), albums });
  if (p === "/sync/library/search") return JSON.stringify({ query: u.searchParams.get("q"), tracks: tracks(8), albums, artists,
    playlists: playlists.slice(0, 3).map((x, i) => ({ ...x, source: "catalog", description: "a long description that shouldn't show", owner: ["Deadlynx", "miyunee", "Mariam"][i] })) });
  return "{}";
}

// a fake server: silent audio, covers, and just enough WebSocket to play the phone's part
function silentWav(seconds) {
  const rate = 8000, n = rate * seconds, b = Buffer.alloc(44 + n);
  b.write("RIFF", 0); b.writeUInt32LE(36 + n, 4); b.write("WAVEfmt ", 8); b.writeUInt32LE(16, 16); b.writeUInt16LE(1, 20);
  b.writeUInt16LE(1, 22); b.writeUInt32LE(rate, 24); b.writeUInt32LE(rate, 28); b.writeUInt16LE(1, 32); b.writeUInt16LE(8, 34);
  b.write("data", 36); b.writeUInt32LE(n, 40); b.fill(128, 44);
  return b;
}
const wav = silentWav(240);
const server = http.createServer((req, res) => {
  if (req.url.startsWith("/rest/stream")) { res.writeHead(200, { "Content-Type": "audio/wav", "Content-Length": wav.length }); res.end(wav); return; }
  if (req.url.startsWith("/rest/getCoverArt")) {
    const id = new URL(req.url, "http://x").searchParams.get("id") || "c0";
    res.writeHead(200, { "Content-Type": "image/svg+xml" });
    res.end(decodeURIComponent(art(Number(id.replace(/\D/g, "")) || 0, "♪").split(",")[1]));
    return;
  }
  res.writeHead(404); res.end();
});
let socket = null;
function frame(text) {
  const p = Buffer.from(text);
  const head = p.length < 126 ? Buffer.from([0x81, p.length]) : p.length < 65536 ? Buffer.from([0x81, 126, p.length >> 8, p.length & 255])
    : Buffer.concat([Buffer.from([0x81, 127]), (() => { const l = Buffer.alloc(8); l.writeBigUInt64BE(BigInt(p.length)); return l; })()]);
  return Buffer.concat([head, p]);
}
server.on("upgrade", (req, sock) => {
  console.log("ws upgrade", req.url.slice(0, 60));
  const key = req.headers["sec-websocket-key"];
  const accept = crypto.createHash("sha1").update(key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").digest("base64");
  sock.write(`HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: ${accept}\r\n\r\n`);
  socket = sock;
  sock.on("error", () => {});
  sendDevices(true);
});
function sendDevices(phonePlaying) {
  if (!socket) return;
  const s = tracks(5).map((t) => t.local);
  socket.write(frame(JSON.stringify({ t: "devices", you: "x", devices: [{ id: "android-1", name: "Infinix X6833B", kind: "phone",
    state: phonePlaying ? { song: s[5 % 5], isPlaying: true, positionMs: 95000, durationMs: 146000, queue: s.slice(1), contextName: "Liked Songs", contextId: "sp:liked:me" } : {} }] })));
}

const wait = (ms) => new Promise((r) => setTimeout(r, ms));
app.whenReady().then(async () => {
  await new Promise((r) => server.listen(0, "127.0.0.1", r));
  const base = `http://127.0.0.1:${server.address().port}`;
  ipcMain.handle("tune:setServer", () => true);
  ipcMain.handle("tune:fetch", (_e, req) => {
    if (req.binary) { const b = stemBytes(req.url); return b ? { status: 200, bytes: b } : { status: 404 }; }
    return { status: 200, body: fixture(req.url, req.method) };
  });
  ipcMain.handle("tune:md5", () => "0".repeat(32));
  ipcMain.handle("tune:device", () => ({ name: "DESKTOP-TUNE", platform: "win32" }));
  // offline downloads, pretended: each song "downloads" in 300 ms
  const savedSongs = {};
  ipcMain.handle("tune:offline:list", () => savedSongs);
  ipcMain.handle("tune:offline:save", async (_e, id) => { await wait(300); savedSongs[id] = 4_000_000; return { bytes: 4_000_000 }; });
  ipcMain.handle("tune:offline:remove", (_e, ids) => { ids.forEach((id) => delete savedSongs[id]); return true; });
  // the mini player, wired as main.cjs does
  let mini = null;
  ipcMain.handle("tune:mini:open", () => {
    mini = new BrowserWindow({ width: 320, height: 380, frame: false, show: false, backgroundColor: "#121212",
      webPreferences: { preload: path.join(__dirname, "preload.cjs"), contextIsolation: true, sandbox: true, backgroundThrottling: false } });
    mini.loadFile(path.join(__dirname, "..", "dist", "index.html"), { hash: "mini" });
    win.webContents.send("tune:mini:open", true);
  });
  ipcMain.handle("tune:mini:close", () => { if (mini) { mini.close(); mini = null; win.webContents.send("tune:mini:open", false); } });
  ipcMain.on("tune:mini:state", (_e, st) => { if (mini) mini.webContents.send("tune:mini:state", st); });
  ipcMain.on("tune:mini:cmd", (_e, c) => win.webContents.send("tune:mini:cmd", c));
  const win = new BrowserWindow({ width: 1600, height: 900, show: false, backgroundColor: "#000", titleBarStyle: "hidden",
    titleBarOverlay: { color: "#000000", symbolColor: "#b3b3b3", height: 64 },
    webPreferences: { preload: path.join(__dirname, "preload.cjs"), contextIsolation: true, sandbox: true, backgroundThrottling: false } });
  win.webContents.on("console-message", (e) => console.log("[page]", e.message));
  const page = path.join(__dirname, "..", "dist", "index.html");
  await win.loadFile(page);
  await win.webContents.executeJavaScript(`localStorage.clear(); 'ok'`);
  await win.loadFile(page);
  await wait(800);
  await shot(win, "1-login.png");
  await win.webContents.executeJavaScript(`
    localStorage.setItem("tune.session", JSON.stringify({ server: "${base}", username: "pandaa", salt: "s", token: "t" }));
    localStorage.setItem("tune.tokens", JSON.stringify({ access: "a.b.c", refresh: "r", expiresAt: Date.now() + 600000, admin: true }));
    'ok'`);
  await win.loadFile(page);
  await wait(2500);
  await shot(win, "2-home-phone-playing.png");
  await click(win, ".popup.devices button.dev");
  await click(win, ".devices-wrap .icon-btn");
  await wait(300);
  await click(win, ".popup.devices button.dev");          // "This computer": take playback over
  await wait(1500);
  await shot(win, "3-home-playing-here.png");
  await click(win, ".top-icon[aria-label='What\\'s New']");
  await wait(1200);
  await shot(win, "4-whats-new.png");
  await click(win, ".top-icon[aria-label='Listening activity']");
  await wait(800);
  await shot(win, "5-activity.png");
  await click(win, ".browse-btn");
  await wait(1500);
  await shot(win, "6-browse.png");
  await click(win, ".sidebar .icon-btn[title='Expand Your Library']");
  await wait(1200);
  await shot(win, "7-library-wide.png");
  await click(win, ".sidebar .icon-btn[title='Collapse Your Library']");
  await click(win, ".pills .pill");
  await wait(500);
  await shot(win, "8-library-playlists.png");
  await click(win, ".lib-item:nth-child(2)");
  await wait(1200);
  await win.webContents.executeJavaScript(`(() => { const r = document.querySelector('.track:not(.head)'); const b = r.getBoundingClientRect();
    r.dispatchEvent(new MouseEvent('contextmenu', { bubbles: true, clientX: b.left + 300, clientY: b.top + 20 })); return 'ok'; })()`);
  await wait(400);
  await win.webContents.executeJavaScript(`(() => { const it = [...document.querySelectorAll('.ctx-item')].find(e => e.textContent.includes('Add to playlist')); it.dispatchEvent(new MouseEvent('mouseover', { bubbles: true })); return 'ok'; })()`);
  await wait(600);
  await shot(win, "9-context-menu.png");
  await win.webContents.executeJavaScript(`document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape' })); window.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape' })); 'ok'`);
  await click(win, ".pb-right .icon-btn[title='Lyrics']");
  await wait(1500);
  await win.webContents.executeJavaScript(`(() => { const a = document.querySelector('audio'); return 'ok'; })()`);
  await shot(win, "10-lyrics.png");
  await click(win, ".top-icon[aria-label='Listening activity']");
  await click(win, ".pb-right .icon-btn[title='Queue']");
  await wait(600);
  await shot(win, "11-queue.png");
  await win.webContents.executeJavaScript(`(() => { const i = document.querySelector('.searchbox input'); const set = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value').set; set.call(i, 'ado'); i.dispatchEvent(new Event('input', { bubbles: true })); return 'ok'; })()`);
  await wait(1500);
  await win.webContents.executeJavaScript(`(() => { const s = [...document.querySelectorAll('.section')].find(e => e.textContent.startsWith('Playlists')); s && s.scrollIntoView(); return 'ok'; })()`);
  await wait(600);
  await shot(win, "12-search-playlists.png");
  await win.webContents.executeJavaScript(`(() => { const s = [...document.querySelectorAll('.section')].find(e => e.textContent.startsWith('Playlists')); const c = s && s.querySelector('.card'); c && c.click(); return !!c; })()`);
  await wait(1500);
  await shot(win, "13-public-playlist.png");
  await wait(500);
  await shot(win, "14-public-playlist-again.png");
  await win.webContents.executeJavaScript(`window.dispatchEvent(new KeyboardEvent('keydown', { key: ',', ctrlKey: true })); 'ok'`);
  await wait(800);
  await click(win, ".settings .toggle");
  await wait(300);
  await win.webContents.executeJavaScript(`(() => { const s = document.querySelectorAll('.settings .set-select')[1]; const set = Object.getOwnPropertyDescriptor(HTMLSelectElement.prototype, 'value').set; set.call(s, 'Bass booster'); s.dispatchEvent(new Event('change', { bubbles: true })); return 'ok'; })()`);
  await wait(600);
  await shot(win, "15-settings.png");
  await wait(300);
  await shot(win, "15-settings-again.png");
  await win.webContents.executeJavaScript(`window.dispatchEvent(new KeyboardEvent('keydown', { key: '/', ctrlKey: true })); 'ok'`);
  await wait(600);
  console.log("shortcuts dialog open:", await win.webContents.executeJavaScript(`document.querySelector('.dialog h2')?.textContent || 'no'`));
  await shot(win, "16-shortcuts.png");
  await wait(300);
  await shot(win, "16-shortcuts-again.png");
  await win.webContents.executeJavaScript(`window.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape' })); 'ok'`);
  await win.webContents.executeJavaScript(`(() => { const r = document.querySelector('.pb-left .li-text'); const b = r.getBoundingClientRect();
    document.querySelector('.q-row').dispatchEvent(new MouseEvent('contextmenu', { bubbles: true, clientX: 900, clientY: 300 })); return 'ok'; })()`);
  await wait(400);
  await win.webContents.executeJavaScript(`(() => { const it = [...document.querySelectorAll('.ctx-item')].find(e => e.textContent.includes('Song info')); it && it.click(); return !!it; })()`);
  await wait(900);
  await shot(win, "17-song-info.png");
  await wait(300);
  await shot(win, "17-song-info-again.png");
  await win.webContents.executeJavaScript(`window.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape' })); 'ok'`);
  await click(win, ".pb-right .icon-btn[title='Sleep timer']");
  await wait(500);
  await shot(win, "18-sleep-timer.png");
  await wait(300);
  await shot(win, "18-sleep-timer-again.png");
  await click(win, ".pb-right .icon-btn[title='Sleep timer']");
  const js = (code) => win.webContents.executeJavaScript(code);
  const both = async (name) => { await wait(500); await shot(win, name + ".png"); await wait(300); await shot(win, name + "-again.png"); };
  await js(`(() => { const it = [...document.querySelectorAll('.lib-item')].find(e => e.textContent.includes('Late night drive')); it && it.click(); return !!it; })()`);
  await wait(1000);
  await both("19-own-playlist");
  await js(`(() => { const b = document.querySelector('.actions .icon-btn[title="More options"]'); const r = b.getBoundingClientRect(); b.dispatchEvent(new MouseEvent('click', { bubbles: true, clientX: r.left + 10, clientY: r.top + 10 })); return 'ok'; })()`);
  await both("20-playlist-more");
  await js(`window.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape' })); document.body.dispatchEvent(new MouseEvent('mousedown', { bubbles: true })); 'ok'`);
  await click(win, ".hero h1");
  await both("21-edit-details");
  await js(`window.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape' })); 'ok'`);
  await js(`(() => { const rows = document.querySelectorAll('.track:not(.head)'); rows[1].dispatchEvent(new MouseEvent('click', { bubbles: true })); return 'ok'; })()`);
  await wait(100);
  await js(`(() => { const rows = document.querySelectorAll('.track:not(.head)'); rows[3].dispatchEvent(new MouseEvent('click', { bubbles: true, shiftKey: true })); return 'ok'; })()`);
  await wait(100);
  await js(`(() => { const rows = document.querySelectorAll('.track:not(.head)');
    const b = rows[2].getBoundingClientRect(); rows[2].dispatchEvent(new MouseEvent('contextmenu', { bubbles: true, clientX: b.left + 400, clientY: b.top + 20 })); return 'ok'; })()`);
  await both("22-bulk-select");
  await js(`document.body.dispatchEvent(new MouseEvent('mousedown', { bubbles: true })); 'ok'`);
  await click(win, ".list-tools .icon-btn[title='Search in list']");
  await wait(300);
  await js(`(() => { const i = document.querySelector('.list-search input'); const set = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value').set; set.call(i, 'star'); i.dispatchEvent(new Event('input', { bubbles: true })); return 'ok'; })()`);
  await both("23-search-in-playlist");
  await js(`(() => { const it = [...document.querySelectorAll('.lib-item')].find(e => e.textContent.includes('Road trips')); it && it.click(); return !!it; })()`);
  await both("24-folder");
  await js(`window.dispatchEvent(new KeyboardEvent('keydown', { key: ',', ctrlKey: true })); 'ok'`);
  await wait(800);
  await click(win, ".settings .toggle[aria-label='Crossfade songs']");
  await wait(200);
  await js(`(() => { const h = [...document.querySelectorAll('.settings h2')].find(e => e.textContent === 'Playback'); h && h.scrollIntoView(); return !!h; })()`);
  await both("25-settings-playback");
  await click(win, ".pb-center .icon-btn[aria-label='Enable shuffle']");
  await wait(200);
  await click(win, ".pb-center .icon-btn[aria-label='Enable Smart Shuffle']");
  await both("26-smart-shuffle");
  console.log("shuffle button:", await js(`[...document.querySelectorAll('.pb-center .icon-btn')].map(b => b.getAttribute('aria-label')).join(' | ')`));
  await click(win, ".pb-right .icon-btn[title='Open Miniplayer']");
  await wait(2500);
  if (mini) {
    await shot(mini, "27-mini.png"); await wait(800); await shot(mini, "27-mini-again.png");
    mini.setSize(420, 150); await wait(800);
    await shot(mini, "28-mini-short.png"); await wait(300); await shot(mini, "28-mini-short-again.png");
    await mini.webContents.executeJavaScript(`document.querySelector('.mini-play').click(); 'ok'`);
    await wait(800);
    console.log("main playing after mini click:", await js(`document.querySelector('.pb-center [aria-label=Pause],.pb-center [aria-label=Play]')?.getAttribute('aria-label')`));
    await both("29-main-with-mini");
  } else console.log("mini window did not open");
  await js(`window.tune.mini && window.tune.mini.close(); 'ok'`);
  await click(win, ".folder-head button");
  await wait(200);
  await click(win, ".pill.x");
  await wait(400);
  await js(`(() => { const p = [...document.querySelectorAll('.pill')].find(e => e.textContent === 'Artists'); p && p.click(); return !!p; })()`);
  await wait(400);
  await js(`(() => { const it = [...document.querySelectorAll('.lib-item')].find(e => e.textContent.includes('Måneskin')); it && it.click(); return !!it; })()`);
  await wait(1200);
  await click(win, ".pill.x");
  await both("30-artist-follow");
  await click(win, ".follow-btn");
  await both("31-artist-following");
  await js(`(() => { const it = [...document.querySelectorAll('.lib-item')].find(e => e.textContent.includes('Late night drive')); it && it.click(); return !!it; })()`);
  await wait(1000);
  await click(win, ".actions .dl-btn");
  await wait(700);
  await both("32-downloading");
  await wait(2500);
  await both("33-downloaded");
  await js(`(() => { const r = [...document.querySelectorAll('.track')].find(e => e.textContent.includes('Hidden')); r && r.scrollIntoView({ block: 'center' }); return !!r; })()`);
  await both("33b-hidden-row");
  await js(`window.dispatchEvent(new KeyboardEvent('keydown', { key: ',', ctrlKey: true })); 'ok'`);
  await wait(800);
  await js(`(() => { const h = [...document.querySelectorAll('.settings h2')].find(e => e.textContent === 'Storage'); h && h.scrollIntoView(); return !!h; })()`);
  await both("34-settings-storage");
  await click(win, ".topbar [aria-label='Home'], .home-btn");
  await js(`(() => { const b = [...document.querySelectorAll('button')].find(e => e.getAttribute('aria-label') === 'Home' || e.title === 'Home'); b && b.click(); return !!b; })()`);
  await wait(1200);
  await js(`(() => { const h = [...document.querySelectorAll('.section h2')].find(e => e.textContent === 'Made for you'); h && h.scrollIntoView(); return !!h; })()`);
  await both("35-made-for-you");
  await js(`(() => { const h = [...document.querySelectorAll('.card-title')].find(e => e.textContent === 'Daily Mix 1'); h && h.click(); return !!h; })()`);
  await wait(800);
  await both("36-mix");
  await js(`(() => { document.querySelector('.avatar').click(); return 'ok'; })()`);
  await wait(300);
  await js(`(() => { const b = [...document.querySelectorAll('.menu-item')].find(e => e.textContent === 'Your stats'); b && b.click(); return !!b; })()`);
  await wait(1000);
  await both("37-stats");
  await js(`(() => { const p = document.querySelector('.main, main'); p && p.scrollBy(0, 700); document.querySelector('.stat-cols')?.scrollIntoView(); return 'ok'; })()`);
  await both("38-stats-more");
  await click(win, ".create-btn, [title='Create']");
  await wait(300);
  await both("39-create-menu");
  await js(`(() => { const b = [...document.querySelectorAll('.create-item')].find(e => e.textContent.includes('prompt')); b && b.click(); return !!b; })()`);
  await wait(600);
  await both("40-prompt-empty");
  await js(`(() => { const b = [...document.querySelectorAll('.prompt-box ~ .pills .pill')][0]; b && b.click(); return !!b; })()`);
  await wait(1000);
  await both("41-prompt-result");
  // batch 6: your server's tools
  await js(`(() => { document.querySelector('.avatar').click(); return 'ok'; })()`);
  await wait(300);
  await both("42-avatar-menu");
  await js(`(() => { const b = [...document.querySelectorAll('.menu-item')].find(e => e.textContent === 'Missing music'); b && b.click(); return !!b; })()`);
  await wait(1000);
  await both("43-missing");
  await js(`(() => { const b = [...document.querySelectorAll('.server-tools .pill')].find(e => e.textContent.startsWith('Review')); b && b.click(); return !!b; })()`);
  await wait(800);
  await both("44-missing-review");
  await js(`(() => { const b = [...document.querySelectorAll('.server-tools .pill')].find(e => e.textContent === 'Albums'); b && b.click(); return !!b; })()`);
  await wait(800);
  await both("45-missing-albums");
  await js(`(() => { document.querySelector('.avatar').click(); return 'ok'; })()`);
  await wait(300);
  await js(`(() => { const b = [...document.querySelectorAll('.menu-item')].find(e => e.textContent === 'Downloads'); b && b.click(); return !!b; })()`);
  await wait(1000);
  await both("46-downloads");
  await js(`(() => { const b = [...document.querySelectorAll('.server-tools .pill')].find(e => e.textContent.startsWith('Not found')); b && b.click(); return !!b; })()`);
  await wait(800);
  await both("47-downloads-notfound");
  await js(`(() => { document.querySelector('.avatar').click(); return 'ok'; })()`);
  await wait(300);
  await js(`(() => { const b = [...document.querySelectorAll('.menu-item')].find(e => e.textContent === 'Import playlists'); b && b.click(); return !!b; })()`);
  await wait(1000);
  await both("48-import");
  await js(`(() => { document.querySelector('.avatar').click(); return 'ok'; })()`);
  await wait(300);
  await js(`(() => { const b = [...document.querySelectorAll('.menu-item')].find(e => e.textContent === 'Settings'); b && b.click(); return !!b; })()`);
  await wait(1000);
  await js(`(() => { const h = [...document.querySelectorAll('.settings h2')].find(e => e.textContent === 'Your server'); h && h.scrollIntoView(); return !!h; })()`);
  await both("49-settings-server");
  await js(`(() => { const h = [...document.querySelectorAll('.set-label')].find(e => e.textContent === 'Instrument separation'); h && h.scrollIntoView({ block: 'center' }); return !!h; })()`);
  await both("50-settings-stems");
  // the instrument mixer
  console.log("playing before mixer:", await js(`document.querySelector('.pb-center [aria-label=Pause],.pb-center [aria-label=Play]')?.getAttribute('aria-label')`));
  await js(`(() => { const b = document.querySelector('.pb-center [aria-label=Play]'); b && b.click(); return 'ok'; })()`);
  await click(win, ".pb-right [aria-label='Instrument mixer']");
  await wait(1200);
  await both("51-mixer-offer");
  await js(`(() => { const b = [...document.querySelectorAll('.mx-offer .save-btn')][0]; b && b.click(); return !!b; })()`);
  await wait(800);
  await both("52-mixer-splitting");
  await wait(7000);
  await both("53-mixer-desk");
  const meters = () => js(`[...document.querySelectorAll('.mx-meter')].map(e => Number(getComputedStyle(e).getPropertyValue('--level') || 0).toFixed(2)).join(' ')`);
  const time = () => js(`document.querySelector('.pb-progress .time')?.textContent`);
  console.log("mixer active:", await js(`document.querySelector('.mx-switch .small')?.textContent`), "| meters:", await meters(), "| time:", await time());
  // acceptance: vocals off, bass up, guitar down, solo piano, EQ while it plays
  const strip = (name) => `[...document.querySelectorAll('.mx-strip')].find(e => e.querySelector('b')?.textContent === '${name}')`;
  const setRange = (sel, v) => js(`(() => { const e = ${sel}; if (!e) return false; const set = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value').set; set.call(e, '${v}'); e.dispatchEvent(new Event('input', { bubbles: true })); return true; })()`);
  await js(`${strip('Vocals')}.querySelector('.mx-power').click(); 'ok'`);
  await setRange(`${strip('Bass')}.querySelector('.mx-fader')`, 1.4);
  await setRange(`${strip('Guitar')}.querySelector('.mx-fader')`, 0.35);
  await setRange(`${strip('Drums')}.querySelectorAll('.mx-eq input')[0]`, 6);
  await setRange(`${strip('Drums')}.querySelectorAll('.mx-eq input')[2]`, -4);
  await wait(1500);
  console.log("after changes: meters:", await meters(), "| time:", await time());
  await both("54-mixer-adjusted");
  await js(`${strip('Piano')}.querySelector('.mx-s').click(); 'ok'`);
  await wait(1500);
  console.log("piano solo: meters:", await meters());
  await both("55-mixer-solo");
  await js(`${strip('Piano')}.querySelector('.mx-s').click(); 'ok'`);
  const t0 = await time();
  await js(`(() => { const s = document.querySelector('.pb-progress input, .pb-progress .slider'); return !!s; })()`);
  await js(`document.querySelector('.pb-center [aria-label=Pause]')?.click(); 'ok'`);
  await wait(1200);
  const tPaused = await time();
  await wait(1200);
  console.log("pause holds position:", tPaused, "->", await time(), "(was", t0, ")");
  await js(`document.querySelector('.pb-center [aria-label=Play]')?.click(); 'ok'`);
  await wait(1500);
  console.log("resumed: time", await time(), "| meters:", await meters());
  await js(`(() => { const b = [...document.querySelectorAll('.mx-presets .pill')][0]; b && b.click(); return !!b; })()`);
  await wait(300);
  await both("56-mixer-presets");
  app.quit();
});

async function click(win, sel) {
  const ok = await win.webContents.executeJavaScript(`(() => { const e = document.querySelector(${JSON.stringify(sel)}); if (!e) return false; e.click(); return true; })()`);
  if (!ok) console.log("not found:", sel);
}
async function shot(win, name) {
  const img = await win.webContents.capturePage();
  fs.writeFileSync(path.join(OUT, name), img.toPNG());
  console.log("saved", name);
}
