import { describe, expect, it, vi } from "vitest";

vi.mock("./api", () => ({ sync: vi.fn(), uploadSync: vi.fn() }));

import { albumDownloadable, canGetSong, intervalLabel, isYoutubeLink, jobLabel, multipart, relTime, sourcesLabel, stateLabel, type MissingAlbum, type SongJob } from "./serverApi";

describe("server tools", () => {
  it("send files the way a browser form does", () => {
    const body = new TextDecoder().decode(multipart([{ name: "file", file: { name: "my \"mix\".csv", type: "text/csv", data: new TextEncoder().encode("a,b\n1,2") } }], "XYZ"));
    expect(body).toBe('--XYZ\r\nContent-Disposition: form-data; name="file"; filename="my %22mix%22.csv"\r\nContent-Type: text/csv\r\n\r\na,b\n1,2\r\n--XYZ--\r\n');
    const plain = new TextDecoder().decode(multipart([{ name: "name", value: "Road" }, { name: "file", file: { name: "x", type: "", data: new Uint8Array([1]) } }], "B"));
    expect(plain).toContain('name="name"\r\n\r\nRoad\r\n--B\r\n');
    expect(plain).toContain("Content-Type: application/octet-stream");
  });

  it("word states like the phone", () => {
    expect(stateLabel("in_library")).toEqual(["In your library", "accent"]);
    expect(stateLabel("not_checked")[0]).toBe("Not downloaded");
    expect(stateLabel("something_new")[0]).toBe("something new");
    const job = (j: Partial<SongJob>): SongJob => ({ id: 1, title: "t", artists: [], status: "queued", source: "soulseek", sources: [], tried: [], ...j });
    expect(jobLabel(job({ status: "done", source: "youtube", format: "m4a" }))[0]).toBe("Saved from YouTube · M4A");
    expect(jobLabel(job({ status: "downloading" }))[0]).toBe("Downloading from Soulseek");
    expect(sourcesLabel(null)).toBe("Soulseek, then YouTube");
    expect(sourcesLabel(["youtube"])).toBe("YouTube");
  });

  it("only offer Download when it makes sense", () => {
    expect(canGetSong("missing")).toBe(true);
    expect(canGetSong("unavailable")).toBe(true);
    for (const s of ["in_library", "needs_review", "queued", "searching", "downloading", "scanning"]) expect(canGetSong(s)).toBe(false);
    const a: MissingAlbum = { key: "k", artist: "A", album: "Al", tracks: 10, missing: 6, liked: 0, state: "missing",
      states: { in_library: 4, missing: 3, queued: 1, needs_review: 1, downloading: 1 } };
    expect(albumDownloadable(a)).toBe(3);
    expect(albumDownloadable({ ...a, album: null })).toBe(0);
  });

  it("recognise YouTube links", () => {
    expect(isYoutubeLink("https://www.youtube.com/watch?v=dQw4w9WgXcQ")).toBe(true);
    expect(isYoutubeLink(" https://youtu.be/dQw4w9WgXcQ?t=3 ")).toBe(true);
    expect(isYoutubeLink("https://music.youtube.com/watch?v=dQw4w9WgXcQ&list=x")).toBe(true);
    expect(isYoutubeLink("https://example.com/watch?v=dQw4w9WgXcQ")).toBe(false);
    expect(isYoutubeLink("youtube.com/watch?v=short")).toBe(false);
  });

  it("say times and intervals plainly", () => {
    const now = Date.parse("2026-12-11T20:00:00Z");
    expect(relTime("2026-12-11T19:55:00Z", now)).toBe("5 min ago");
    expect(relTime("2026-12-11T22:00:00Z", now)).toBe("in 2 h");
    expect(relTime("2026-12-11T20:00:20Z", now)).toBe("just now");
    expect(relTime(null, now)).toBeNull();
    expect(intervalLabel(1)).toBe("Every hour");
    expect(intervalLabel(6)).toBe("Every 6 hours");
    expect(intervalLabel(24)).toBe("Every day");
    expect(intervalLabel(48)).toBe("Every 2 days");
  });
});
