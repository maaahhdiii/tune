import { beforeEach, describe, expect, it, vi } from "vitest";

const posted: unknown[] = [];
vi.mock("./api", () => ({ sync: (_p: string, o: { body: unknown }) => { posted.push(o.body); return Promise.resolve({}); } }));

const mem = new Map<string, string>();
vi.stubGlobal("localStorage", { getItem: (k: string) => mem.get(k) ?? null, setItem: (k: string, v: string) => void mem.set(k, v) });
let now = 0;
vi.stubGlobal("performance", { now: () => now });

import { finish, trackListen } from "./listens";

const song = { id: "s1", title: "One", artist: "A" };
/** Plays `secs` seconds of a song in 250 ms time updates. */
function play(s: typeof song, secs: number, isPrivate = false) {
  for (let t = 0; t <= secs * 4; t++) { trackListen(s, true, isPrivate); now += 250; }
}

describe("listens", () => {
  beforeEach(() => { posted.length = 0; mem.clear(); });

  it("count a song after 30 seconds and send it", async () => {
    play(song, 31);
    finish();
    await Promise.resolve();
    expect(posted).toHaveLength(1);
    const body = posted[0] as { device: string; listens: { songId: string; listenedMs: number }[] };
    expect(body.device).toBe("desktop");
    expect(body.listens[0].songId).toBe("s1");
    expect(body.listens[0].listenedMs).toBeGreaterThanOrEqual(30_000);
  });

  it("skip songs played for less than 30 seconds", () => {
    play(song, 20);
    finish();
    expect(posted).toHaveLength(0);
  });

  it("keep nothing in a private session", () => {
    play(song, 60, true);
    finish();
    expect(posted).toHaveLength(0);
  });

  it("do not count paused time", () => {
    trackListen(song, true, false);
    for (let t = 0; t < 200; t++) { now += 250; trackListen(song, false, false); }
    finish();
    expect(posted).toHaveLength(0);
  });
});
