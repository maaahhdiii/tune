import { describe, expect, it, vi } from "vitest";

const scrobbles: string[] = [];
vi.mock("../src/api", () => ({
  getSession: () => ({ server: "https://music.example", username: "ann", salt: "s", token: "t" }),
  streamUrl: (id: string) => `https://music.example/rest/stream?id=${id}`,
  artOf: () => undefined,
  scrobble: (id: string) => { scrobbles.push(id); return Promise.resolve(); },
}));

import * as P from "../src/player";

describe("private session", () => {
  it("keeps nothing in Recently played and scrobbles nothing", () => {
    P.privateSession.set(true);
    P.play([{ id: "secret", title: "Secret" }]);
    expect(P.played.get().some((p) => p.song.id === "secret")).toBe(false);
    expect(scrobbles).not.toContain("secret");
  });
  it("a normal session remembers what played, newest first, once each", () => {
    P.privateSession.set(false);
    P.play([{ id: "a", title: "A" }], 0, { contextName: "Mix", contextId: "srv:x" });
    P.play([{ id: "b", title: "B" }]);
    P.play([{ id: "a", title: "A" }]);
    expect(P.played.get().map((p) => p.song.id)).toEqual(["a", "b"]);
    expect(scrobbles).toContain("a");
  });
});
