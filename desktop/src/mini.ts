// The main window's side of the mini player: send it what is playing, act on the buttons pressed there.
import { artOf } from "./api";
import { controls, view } from "./connect";
import { likes, toggleLike } from "./likes";
import { Store } from "./store";

/** What the mini window draws. Plain data only: it crosses to another window. */
export interface MiniState {
  title?: string; artist?: string; art?: string; liked: boolean;
  isPlaying: boolean; positionMs: number; durationMs: number; at: number;
  shuffle: boolean; smart: boolean; repeat: string; remote?: string;
}

export const miniOpen = new Store(false);

export function snapshot(): MiniState {
  const v = view.get();
  const s = v.song;
  return {
    title: s?.title, artist: s?.artist, art: s ? artOf(s, 640) : undefined, liked: !!s && likes.get().has(s.id),
    isPlaying: v.isPlaying, positionMs: Math.round(v.positionMs), durationMs: Math.round(v.durationMs), at: Date.now(),
    shuffle: v.shuffle, smart: !!v.smart, repeat: v.repeat, remote: v.remote?.name,
  };
}

let started = false;
export function startMiniBridge() {
  const m = window.tune.mini;
  if (started || !m) return;
  started = true;
  let last = "";
  let lastSent = 0;
  const push = (force = false) => {
    if (!miniOpen.get()) return;
    const st = snapshot();
    // the position moves many times a second; the mini window counts it on by itself between updates
    const key = JSON.stringify({ ...st, positionMs: 0, at: 0 });
    if (!force && key === last && Date.now() - lastSent < 2000) return;
    last = key; lastSent = Date.now();
    m.send(st);
  };
  view.subscribe(() => push());
  likes.subscribe(() => push(true));
  m.onOpen((open) => { miniOpen.set(open); if (open) push(true); });
  m.onCommand(({ cmd, value }) => {
    const v = view.get();
    switch (cmd) {
      case "hello": push(true); return;
      case "toggle": controls.togglePlay(); break;
      case "next": controls.next(); break;
      case "previous": controls.previous(); break;
      case "shuffle": controls.toggleShuffle(); break;
      case "repeat": controls.cycleRepeat(); break;
      case "seek": if (value != null && v.durationMs > 0) controls.seek(Math.max(0, Math.min(1, value)) * v.durationMs); break;
      case "like": if (v.song) toggleLike(v.song.id); break;
    }
    setTimeout(() => push(true), 50);
  });
}

export function toggleMini() {
  const m = window.tune.mini;
  if (!m) return;
  if (miniOpen.get()) void m.close(); else void m.open();
}
