// Tune for Windows: the window, and the few things the page can't do itself.
const { app, BrowserWindow, Menu, ipcMain, net, protocol, session, shell, nativeTheme } = require("electron");
const { Readable } = require("node:stream");
const crypto = require("node:crypto");
const fs = require("node:fs");
const os = require("node:os");
const path = require("node:path");

const DEV_URL = process.env.TUNE_DEV_URL;   // set by `npm run dev` style launches; otherwise the built page
let win = null;
let mini = null;   // the mini player: a small window kept on top that shows and steers what the main window plays
// Requests from the page go only to the server you signed in to (set at sign-in), never anywhere else.
let allowedOrigin = null;

// ---------------------------------------------------------------- offline downloads
// Songs you download are kept in <userData>/offline/<song id> and played from tune-offline://song/<id>,
// so they play without the server. index.json remembers each file's type and size.
protocol.registerSchemesAsPrivileged([{ scheme: "tune-offline",
  privileges: { standard: true, secure: true, supportFetchAPI: true, stream: true, corsEnabled: true } }]);
const SONG_ID = /^[A-Za-z0-9_-]{1,100}$/;
const offlineDir = () => path.join(app.getPath("userData"), "offline");
let offlineIndex = null;
function index() {
  if (!offlineIndex) {
    try { offlineIndex = JSON.parse(fs.readFileSync(path.join(offlineDir(), "index.json"), "utf8")); } catch { offlineIndex = {}; }
    // forget entries whose file is gone
    for (const id of Object.keys(offlineIndex)) if (!fs.existsSync(path.join(offlineDir(), id))) delete offlineIndex[id];
  }
  return offlineIndex;
}
function saveIndex() {
  fs.mkdirSync(offlineDir(), { recursive: true });
  fs.writeFileSync(path.join(offlineDir(), "index.json"), JSON.stringify(index()));
}
function serveOffline(req) {
  const id = decodeURIComponent(new URL(req.url).pathname.replace(/^\//, ""));
  const meta = SONG_ID.test(id) ? index()[id] : null;
  if (!meta) return new Response("Not downloaded", { status: 404 });
  const file = path.join(offlineDir(), id);
  const size = fs.statSync(file).size;
  const headers = { "Content-Type": meta.type || "audio/mpeg", "Accept-Ranges": "bytes", "Access-Control-Allow-Origin": "*" };
  // the <audio> element asks for parts of the file when you seek
  const m = /bytes=(\d*)-(\d*)/.exec(req.headers.get("range") || "");
  if (m && (m[1] || m[2])) {
    let start = m[1] ? Number(m[1]) : size - Number(m[2]);
    let end = m[1] && m[2] ? Number(m[2]) : size - 1;
    start = Math.max(0, start); end = Math.min(size - 1, end);
    if (start > end) return new Response(null, { status: 416, headers: { ...headers, "Content-Range": `bytes */${size}` } });
    return new Response(Readable.toWeb(fs.createReadStream(file, { start, end })), { status: 206,
      headers: { ...headers, "Content-Range": `bytes ${start}-${end}/${size}`, "Content-Length": String(end - start + 1) } });
  }
  return new Response(Readable.toWeb(fs.createReadStream(file)), { status: 200, headers: { ...headers, "Content-Length": String(size) } });
}
ipcMain.handle("tune:offline:list", () => Object.fromEntries(Object.entries(index()).map(([id, m]) => [id, m.bytes])));
ipcMain.handle("tune:offline:save", async (_e, id, url) => {
  if (!SONG_ID.test(String(id))) return { error: "bad id" };
  const u = new URL(url);
  if (!allowedOrigin || u.origin !== allowedOrigin) return { error: "Blocked: not your Tune server" };
  fs.mkdirSync(offlineDir(), { recursive: true });
  const part = path.join(offlineDir(), id + ".part");
  try {
    const res = await net.fetch(u.toString());
    const type = (res.headers.get("content-type") || "").split(";")[0];
    if (!res.ok || !res.body || !/^audio\/|^application\/octet-stream$/.test(type)) return { error: `The server answered ${res.status}` };
    await new Promise((resolve, reject) => {
      const out = fs.createWriteStream(part);
      Readable.fromWeb(res.body).on("error", reject).pipe(out).on("finish", resolve).on("error", reject);
    });
    const bytes = fs.statSync(part).size;
    fs.renameSync(part, path.join(offlineDir(), id));
    index()[id] = { type: type === "application/octet-stream" ? "audio/mpeg" : type, bytes };
    saveIndex();
    return { bytes };
  } catch (err) {
    try { fs.rmSync(part, { force: true }); } catch {}
    return { error: String(err && err.message || err) };
  }
});
ipcMain.handle("tune:offline:remove", (_e, ids) => {
  for (const id of Array.isArray(ids) ? ids : []) {
    if (!SONG_ID.test(String(id))) continue;
    try { fs.rmSync(path.join(offlineDir(), id), { force: true }); } catch {}
    delete index()[id];
  }
  saveIndex();
  return true;
});

const stateFile = () => path.join(app.getPath("userData"), "window.json");
function loadBounds() {
  try { return JSON.parse(fs.readFileSync(stateFile(), "utf8")); } catch { return { width: 1280, height: 800 }; }
}
function saveBounds() {
  if (!win || win.isDestroyed()) return;
  try { fs.writeFileSync(stateFile(), JSON.stringify({ ...win.getNormalBounds(), maximized: win.isMaximized() })); } catch {}
}

function createWindow() {
  const b = loadBounds();
  nativeTheme.themeSource = "dark";
  win = new BrowserWindow({
    x: b.x, y: b.y, width: b.width || 1280, height: b.height || 800, minWidth: 900, minHeight: 600,
    backgroundColor: "#000000",
    title: "Tune",
    icon: path.join(__dirname, "..", "build", "icon.png"),
    // Spotify's look: no title bar, the page draws the top row; Windows keeps its own min/max/close buttons
    titleBarStyle: "hidden",
    titleBarOverlay: { color: "#000000", symbolColor: "#b3b3b3", height: 64 },
    show: false,
    webPreferences: {
      preload: path.join(__dirname, "preload.cjs"),
      contextIsolation: true,
      sandbox: true,
      nodeIntegration: false,
      backgroundThrottling: false,   // keep the music and the Connect link going when minimised
    },
  });
  if (b.maximized) win.maximize();
  // TUNE_SMOKE=1: start hidden, report that the page loaded, and quit (a check after packaging)
  if (process.env.TUNE_SMOKE) {
    win.webContents.once("did-finish-load", async () => {
      // the page draws itself a moment after loading (its code is loaded in parts), so give it a few seconds
      let ok = await win.webContents.executeJavaScript(`new Promise((done) => { let n = 0; const t = setInterval(() => {
        const ok = typeof window.tune === 'object' && !!document.querySelector('#root').children.length;
        if (ok || ++n > 50) { clearInterval(t); done(ok); } }, 100); })`);
      // and the offline-downloads address answers (404: nothing is downloaded in the check's profile)
      const offline = await net.fetch("tune-offline://song/smoke-check").then((r) => r.status, (e) => String(e));
      if (offline !== 404) console.log("offline downloads address:", offline);
      ok = ok && offline === 404;
      console.log(ok ? "SMOKE OK" : "SMOKE FAILED");
      app.exit(ok ? 0 : 1);
    });
  } else win.once("ready-to-show", () => win.show());
  win.on("close", saveBounds);
  win.on("closed", () => { if (mini && !mini.isDestroyed()) mini.close(); });

  // the page never navigates away or opens windows; links open in the browser
  win.webContents.setWindowOpenHandler(({ url }) => {
    if (/^https?:\/\//.test(url)) shell.openExternal(url);
    return { action: "deny" };
  });
  win.webContents.on("will-navigate", (e, url) => {
    if (!DEV_URL || !url.startsWith(DEV_URL)) e.preventDefault();
  });

  if (DEV_URL) win.loadURL(DEV_URL);
  else win.loadFile(path.join(__dirname, "..", "dist", "index.html"));
}

ipcMain.handle("tune:setServer", (_e, url) => {
  try {
    const u = new URL(url);
    if (u.protocol !== "https:" && u.protocol !== "http:") throw new Error("bad protocol");
    allowedOrigin = u.origin;
    return true;
  } catch { allowedOrigin = null; return false; }
});

// The server sends no CORS headers (the phone app doesn't need them), so the page's API calls go through here.
ipcMain.handle("tune:fetch", async (_e, req) => {
  const url = new URL(req.url);
  if (!allowedOrigin || url.origin !== allowedOrigin) return { status: 0, error: "Blocked: not your Tune server" };
  try {
    const res = await net.fetch(url.toString(), {
      method: req.method || "GET",
      headers: req.headers || {},
      body: req.body ?? undefined,
    });
    // binary: the mixer's stem audio (an ArrayBuffer for Web Audio to decode), at most 32 MB a file
    if (req.binary) {
      const buf = Buffer.from(await res.arrayBuffer());
      if (buf.length > 32 * 1024 * 1024) return { status: 0, error: "File too large" };
      return { status: res.status, bytes: new Uint8Array(buf.buffer, buf.byteOffset, buf.length) };
    }
    return { status: res.status, body: await res.text() };
  } catch (err) {
    return { status: 0, error: String(err && err.message || err) };
  }
});

// ---------------------------------------------------------------- mini player
// The music stays in the main window; the mini window only draws the state it is sent and sends back commands.
const miniFile = () => path.join(app.getPath("userData"), "mini.json");
function openMini() {
  if (mini && !mini.isDestroyed()) { mini.show(); mini.focus(); return; }
  let b = {};
  try { b = JSON.parse(fs.readFileSync(miniFile(), "utf8")); } catch {}
  mini = new BrowserWindow({
    x: b.x, y: b.y, width: b.width || 320, height: b.height || 380, minWidth: 260, minHeight: 112,
    frame: false, alwaysOnTop: true, skipTaskbar: false, maximizable: false, fullscreenable: false,
    backgroundColor: "#121212", title: "Tune mini player", icon: path.join(__dirname, "..", "build", "icon.png"), show: false,
    webPreferences: { preload: path.join(__dirname, "preload.cjs"), contextIsolation: true, sandbox: true, nodeIntegration: false },
  });
  mini.setAlwaysOnTop(true, "floating");
  mini.webContents.setWindowOpenHandler(() => ({ action: "deny" }));
  mini.webContents.on("will-navigate", (e) => e.preventDefault());
  mini.once("ready-to-show", () => mini && mini.show());
  mini.on("close", () => { try { fs.writeFileSync(miniFile(), JSON.stringify(mini.getBounds())); } catch {} });
  mini.on("closed", () => { mini = null; if (win && !win.isDestroyed()) win.webContents.send("tune:mini:open", false); });
  if (DEV_URL) mini.loadURL(DEV_URL + "#mini");
  else mini.loadFile(path.join(__dirname, "..", "dist", "index.html"), { hash: "mini" });
  if (win && !win.isDestroyed()) win.webContents.send("tune:mini:open", true);
}
ipcMain.handle("tune:mini:open", (e) => { if (win && e.sender === win.webContents) openMini(); });
ipcMain.handle("tune:mini:close", () => { if (mini && !mini.isDestroyed()) mini.close(); });
// main window → mini: what is playing
ipcMain.on("tune:mini:state", (e, state) => {
  if (win && e.sender === win.webContents && mini && !mini.isDestroyed()) mini.webContents.send("tune:mini:state", state);
});
// mini → main window: a button was pressed
ipcMain.on("tune:mini:cmd", (e, cmd) => {
  if (!mini || e.sender !== mini.webContents || !win || win.isDestroyed()) return;
  if (cmd && cmd.cmd === "expand") { if (win.isMinimized()) win.restore(); win.show(); win.focus(); mini.close(); return; }
  win.webContents.send("tune:mini:cmd", cmd);
});

ipcMain.handle("tune:md5", (_e, text) => crypto.createHash("md5").update(String(text)).digest("hex"));
ipcMain.handle("tune:device", () => ({ name: os.hostname(), platform: process.platform }));

const single = app.requestSingleInstanceLock();
if (!single) app.quit();
else {
  app.on("second-instance", () => { if (win) { if (win.isMinimized()) win.restore(); win.focus(); } });
  app.whenReady().then(() => {
    // The equalizer runs the audio through Web Audio, which needs CORS on the stream. Navidrome sends none,
    // so it's added here, only for audio from the server you signed in to.
    session.defaultSession.webRequest.onHeadersReceived((details, cb) => {
      const headers = details.responseHeaders || {};
      if (allowedOrigin && details.url.startsWith(allowedOrigin + "/rest/stream")) {
        for (const k of Object.keys(headers)) if (k.toLowerCase() === "access-control-allow-origin") delete headers[k];
        headers["Access-Control-Allow-Origin"] = ["*"];
      }
      cb({ responseHeaders: headers });
    });
    // Electron's default menu takes Ctrl+R (reload), Ctrl+W and others that Spotify uses for playback
    // (Ctrl+R is repeat). A hidden menu keeps only editing, zoom, full screen and the developer tools.
    Menu.setApplicationMenu(Menu.buildFromTemplate([
      { role: "editMenu" },
      { label: "View", submenu: [{ role: "zoomIn" }, { role: "zoomOut" }, { role: "resetZoom" }, { role: "togglefullscreen" }, { role: "toggleDevTools" }] },
    ]));
    protocol.handle("tune-offline", serveOffline);
    createWindow();
  });
  app.on("window-all-closed", () => app.quit());
}
