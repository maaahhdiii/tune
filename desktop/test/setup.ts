// Just enough of a browser for the player and Connect to run under Node.
const mem = new Map<string, string>();
(globalThis as any).localStorage = {
  getItem: (k: string) => (mem.has(k) ? mem.get(k)! : null),
  setItem: (k: string, v: string) => void mem.set(k, String(v)),
  removeItem: (k: string) => void mem.delete(k),
};
class FakeAudio extends EventTarget {
  src = ""; currentTime = 0; volume = 1; duration = NaN; preload = "";
  paused = true;
  play() { this.paused = false; this.dispatchEvent(new Event("playing")); return Promise.resolve(); }
  pause() { this.paused = true; this.dispatchEvent(new Event("pause")); }
}
(globalThis as any).Audio = FakeAudio;
export class FakeSocket {
  static OPEN = 1;
  static last: FakeSocket | null = null;
  readyState = 1;
  sent: any[] = [];
  onopen: (() => void) | null = null;
  onmessage: ((e: { data: string }) => void) | null = null;
  onclose: ((e: { code: number }) => void) | null = null;
  constructor(public url: string) { FakeSocket.last = this; }
  send(text: string) { this.sent.push(JSON.parse(text)); }
  close() {}
  receive(msg: object) { this.onmessage?.({ data: JSON.stringify(msg) }); }
}
(globalThis as any).WebSocket = FakeSocket;
(globalThis as any).window = globalThis;
(globalThis as any).tune = { device: async () => ({ name: "TEST-PC", platform: "win32" }) };
