// What the page may ask of the app (nothing else from Node or Electron reaches it).
const { contextBridge, ipcRenderer } = require("electron");

contextBridge.exposeInMainWorld("tune", {
  setServer: (url) => ipcRenderer.invoke("tune:setServer", url),
  fetch: (req) => ipcRenderer.invoke("tune:fetch", req),
  md5: (text) => ipcRenderer.invoke("tune:md5", text),
  device: () => ipcRenderer.invoke("tune:device"),
  offline: {
    list: () => ipcRenderer.invoke("tune:offline:list"),
    save: (id, url) => ipcRenderer.invoke("tune:offline:save", id, url),
    remove: (ids) => ipcRenderer.invoke("tune:offline:remove", ids),
  },
  mini: {
    open: () => ipcRenderer.invoke("tune:mini:open"),
    close: () => ipcRenderer.invoke("tune:mini:close"),
    // main window side
    send: (state) => ipcRenderer.send("tune:mini:state", state),
    onCommand: (cb) => { ipcRenderer.on("tune:mini:cmd", (_e, c) => cb(c)); },
    onOpen: (cb) => { ipcRenderer.on("tune:mini:open", (_e, open) => cb(!!open)); },
    // mini window side
    command: (cmd) => ipcRenderer.send("tune:mini:cmd", cmd),
    onState: (cb) => { ipcRenderer.on("tune:mini:state", (_e, s) => cb(s)); },
  },
});
