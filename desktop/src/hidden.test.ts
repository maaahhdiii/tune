import { describe, expect, it } from "vitest";
import { withoutHidden } from "./hidden";

const songs = ["a", "b", "c", "d"].map((id) => ({ id, title: id }));

describe("hidden songs", () => {
  it("are skipped, and the chosen song keeps its place", () => {
    const r = withoutHidden(songs, 2, new Set(["b"]));
    expect(r.songs.map((s) => s.id)).toEqual(["a", "c", "d"]);
    expect(r.songs[r.index].id).toBe("c");
  });
  it("still play when you pick one yourself", () => {
    const r = withoutHidden(songs, 1, new Set(["b", "c"]));
    expect(r.songs.map((s) => s.id)).toEqual(["a", "b", "d"]);
    expect(r.index).toBe(1);
  });
  it("shuffle (no chosen song) drops them all", () => {
    const r = withoutHidden(songs, -1, new Set(["a"]));
    expect(r.songs.map((s) => s.id)).toEqual(["b", "c", "d"]);
    expect(r.index).toBe(0);
  });
});

describe("nothing hidden", () => {
  it("never gives a negative start", () => {
    expect(withoutHidden(songs, -1, new Set()).index).toBe(0);
  });
});
