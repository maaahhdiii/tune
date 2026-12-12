import { describe, expect, it } from "vitest";
import { applyPreset, chunkAt, chunkSpan, cleanMix, defaultMix, fileStart, isDefaultMix, splitEstimate, stemGains, toggleMuteAll, update } from "./stemsApi";

const man = { chunkSeconds: 20, padSeconds: 1, chunks: 11, duration: 209.7 };

describe("mixer rules", () => {
  it("off and muted stems are silent; volume passes through", () => {
    let m = update(defaultMix(), "vocals", { on: false });
    m = update(m, "bass", { vol: 1.4 });
    m = update(m, "guitar", { vol: 0.3, mute: true });
    const g = stemGains(m);
    expect(g.vocals).toBe(0);
    expect(g.bass).toBe(1.4);
    expect(g.guitar).toBe(0);
    expect(g.drums).toBe(1);
  });

  it("solo plays only soloed stems (a soloed stem that's off doesn't count)", () => {
    let m = update(defaultMix(), "piano", { solo: true, vol: 0.8 });
    expect(stemGains(m)).toEqual({ vocals: 0, drums: 0, bass: 0, guitar: 0, piano: 0.8, other: 0 });
    m = update(m, "piano", { on: false });
    expect(stemGains(m).drums).toBe(1);
  });

  it("cleans settings like the server (clamps, unknown stems dropped)", () => {
    const m = cleanMix({ master: 7, stems: { vocals: { vol: -2, eq: { low: 99, mid: "x" } }, kazoo: {} } });
    expect(m.master).toBe(1.5);
    expect(m.stems.vocals.vol).toBe(0);
    expect(m.stems.vocals.eq).toEqual({ low: 12, mid: 0, high: 0 });
    expect(Object.keys(m.stems)).toHaveLength(6);
    expect(cleanMix(null)).toEqual(defaultMix());
  });

  it("mute all toggles; presets keep the song's own on/off; default detection", () => {
    const all = toggleMuteAll(defaultMix());
    expect(Object.values(all.stems).every((s) => s.mute)).toBe(true);
    expect(Object.values(toggleMuteAll(all).stems).every((s) => !s.mute)).toBe(true);
    const preset = update(defaultMix(), "vocals", { on: false });
    const applied = applyPreset({ ...defaultMix(), enabled: false }, preset);
    expect(applied.enabled).toBe(false);
    expect(applied.stems.vocals.on).toBe(false);
    expect(isDefaultMix({ ...defaultMix(), enabled: false })).toBe(true);
    expect(isDefaultMix(preset)).toBe(false);
  });
});

describe("chunk timing", () => {
  it("finds the chunk and where its file starts", () => {
    expect(chunkAt(0, man)).toBe(0);
    expect(chunkAt(19.99, man)).toBe(0);
    expect(chunkAt(20, man)).toBe(1);
    expect(chunkAt(209.7, man)).toBe(10);
    expect(chunkAt(999, man)).toBe(10);
    expect(fileStart(0, man)).toBe(0);
    expect(fileStart(3, man)).toBe(59);          // 1 s of the previous chunk first
    expect(chunkSpan(10, man)).toEqual([200, 209.7]);
  });

  it("estimates split time from the worker's speed", () => {
    expect(splitEstimate(210, 180)).toBe("about 11 min");
    expect(splitEstimate(undefined, 180)).toBeNull();
  });
});

describe("splits with fewer stems", () => {
  it("lists only the stems a split made, in the apps' order", async () => {
    const { stemsIn, stemList } = await import("./stemsApi");
    const man = { stems: [{ name: "other" }, { name: "vocals" }, { name: "bass" }, { name: "drums" }] };
    expect(stemsIn(man)).toEqual(["vocals", "drums", "bass", "other"]);
    expect(stemsIn(null)).toHaveLength(6);
    expect(stemList(["vocals", "drums", "bass", "other"])).toBe("vocals, drums, bass and other");
  });
});
