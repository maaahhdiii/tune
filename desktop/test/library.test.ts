import { describe, expect, it } from "vitest";
import { releaseType, trackOf } from "../src/server";
import { ago, libraryKey } from "../src/util";

describe("What's New times", () => {
  const now = Date.parse("2026-12-11T12:00:00Z");
  it("reads like Spotify's", () => {
    expect(ago("2026-12-11T11:59:30Z", now)).toBe("just now");
    expect(ago("2026-12-11T11:20:00Z", now)).toBe("40 minutes ago");
    expect(ago("2026-12-10T23:00:00Z", now)).toBe("13 hours ago");
    expect(ago("2026-12-10T10:00:00Z", now)).toBe("yesterday");
    expect(ago("2026-12-09T12:00:00Z", now)).toBe("2 days ago");
    expect(ago("2026-11-27T12:00:00Z", now)).toBe("2 weeks ago");
    expect(ago(undefined, now)).toBe("");
  });
});

describe("Your Library keys", () => {
  it("match the ids songs are played from, so Recents sorts by both", () => {
    expect(libraryKey({ name: "playlist", id: "abc" })).toBe("sp:playlist:abc");
    expect(libraryKey({ name: "liked" })).toBe("sp:liked:me");
    expect(libraryKey({ name: "splaylist", id: "7" })).toBe("srv:playlist:7");
    expect(libraryKey({ name: "home" })).toBeNull();
  });
});

describe("server songs", () => {
  it("show in the track list and are always playable", () => {
    const t = trackOf({ id: "s1", title: "Echoplex", artist: "Nine Inch Nails", album: "The Slip", albumId: "a1", duration: 285 });
    expect(t.artists).toEqual(["Nine Inch Nails"]);
    expect(t.durationMs).toBe(285_000);
    expect(t.local?.albumId).toBe("a1");
    expect(t.playable).toBe(true);
  });
  it("call one to three songs a single", () => {
    expect(releaseType({ id: "a", name: "x", songCount: 1 })).toBe("Single");
    expect(releaseType({ id: "a", name: "x", songCount: 10 })).toBe("Album");
  });
});

