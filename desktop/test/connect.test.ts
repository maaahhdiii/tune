import { beforeAll, describe, expect, it, vi } from "vitest";
import { FakeSocket } from "./setup";

vi.mock("../src/api", () => ({
  getSession: () => ({ server: "https://music.example", username: "ann", salt: "s", token: "t" }),
  connectUrl: async (id: string, name: string) => `wss://music.example/sync/connect/ws?id=${id}&name=${name}`,
  accessToken: async () => "tok",
  streamUrl: (id: string) => `https://music.example/rest/stream?id=${id}`,
  artOf: () => undefined,
  scrobble: () => Promise.resolve(),
}));

import * as C from "../src/connect";
import * as P from "../src/player";

const song = (id: string, duration = 200) => ({ id, title: "Song " + id, artist: "A", duration });
const phone = (state: object = {}) => ({ id: "android-1", name: "Infinix X6833B", kind: "phone", state });
let ws: FakeSocket;

beforeAll(async () => {
  await C.startConnect();
  await new Promise((r) => setTimeout(r, 0));
  ws = FakeSocket.last!;
  ws.onopen!();
});

describe("Tune Connect on the computer", () => {
  it("connects as this computer", () => {
    expect(ws.url).toContain("name=TEST-PC");
    expect(C.connected.get()).toBe(true);
    expect(ws.sent[0]).toEqual({ t: "state", state: {} });   // nothing plays yet
  });

  it("follows the phone when it starts playing, and moves its progress forward", () => {
    ws.receive({ t: "devices", you: C.deviceId, devices: [{ id: C.deviceId, name: "TEST-PC", kind: "computer", state: {} },
      phone({ song: song("p1"), isPlaying: true, positionMs: 10_000, durationMs: 200_000, queue: [song("p2")] })] });
    const t = C.target.get()!;
    expect(t.device.id).toBe("android-1");
    const v = C.remoteView(t, t.receivedAt + 5_000);
    expect(v.positionMs).toBe(15_000);
    expect(v.remote?.name).toBe("Infinix X6833B");
    expect(C.remoteView(t, t.receivedAt + 999_000).positionMs).toBe(200_000);   // never past the end
    expect(C.view.get().song?.id).toBe("p1");
  });

  it("sends the controls to the phone while it plays there", () => {
    ws.sent = [];
    C.controls.togglePlay();
    C.controls.seek(42_000);
    C.controls.next();
    expect(ws.sent.map((m) => [m.t, m.to, m.cmd.action])).toEqual([
      ["cmd", "android-1", "toggle"], ["cmd", "android-1", "seek"], ["cmd", "android-1", "next"]]);
    expect(ws.sent[1].cmd.positionMs).toBe(42_000);
    expect(P.local.get().queue).toEqual([]);   // nothing played here
  });

  it("takes playback over from the phone at the same moment", () => {
    ws.sent = [];
    C.transferTo(null);
    expect(C.target.get()).toBeNull();
    const s = P.local.get();
    expect(s.queue.map((x) => x.id)).toEqual(["p1", "p2"]);
    expect(s.isPlaying).toBe(true);
    expect(ws.sent.find((m) => m.t === "cmd")).toEqual({ t: "cmd", to: "android-1", cmd: { action: "pause" } });
  });

  it("reports what it plays, without Spotify image links", () => {
    P.play([{ ...song("c1"), image: "https://i.scdn.co/x" }, song("c2")], 0);
    const st = C.localDeviceState();
    expect(st.song).toEqual(song("c1"));
    expect(st.queue).toEqual([song("c2")]);
    expect(st.isPlaying).toBe(true);
    expect(ws.sent.at(-1).t).toBe("state");
  });

  it("sends playback to the phone and pauses here", () => {
    ws.receive({ t: "devices", you: C.deviceId, devices: [phone({})] });
    ws.sent = [];
    C.transferTo("android-1");
    const load = ws.sent.find((m) => m.t === "cmd");
    expect(load.to).toBe("android-1");
    expect(load.cmd.action).toBe("load");
    expect(load.cmd.songs.map((x: any) => x.id)).toEqual(["c1", "c2"]);
    expect(P.local.get().isPlaying).toBe(false);
    expect(C.target.get()?.device.id).toBe("android-1");
  });

  it("runs the phone's commands here, and a load hands the controls back", () => {
    C.execute({ action: "load", songs: [song("x1"), song("x2")], index: 1, positionMs: 0, play: true });
    expect(C.target.get()).toBeNull();
    expect(P.current()?.id).toBe("x2");
    C.execute({ action: "volume", volume: 0.25 });
    expect(P.local.get().volume).toBe(0.25);
    C.execute({ action: "pause" });
    expect(P.local.get().isPlaying).toBe(false);
  });

  it("forgets a device that left", () => {
    C.transferTo("android-1");
    ws.receive({ t: "devices", you: C.deviceId, devices: [] });
    expect(C.target.get()).toBeNull();
  });
});
