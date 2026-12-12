// The mini player window (#mini): a small always-on-top view of what the main window plays.
// It holds no music and no sign-in; everything comes from, and goes back to, the main window.
import { useEffect, useRef, useState } from "react";
import { Icon } from "./icons";
import type { MiniState } from "./mini";

const send = (cmd: string, value?: number) => window.tune.mini?.command({ cmd, value });
const fmt = (ms: number) => {
  const s = Math.max(0, Math.floor(ms / 1000));
  return `${Math.floor(s / 60)}:${String(s % 60).padStart(2, "0")}`;
};

export default function Mini() {
  const [st, setSt] = useState<MiniState | null>(null);
  const [, tick] = useState(0);
  const bar = useRef<HTMLDivElement>(null);
  useEffect(() => {
    document.title = "Tune mini player";
    window.tune.mini?.onState(setSt);
    send("hello");
    const t = setInterval(() => tick((n) => n + 1), 500);
    const onKey = (e: KeyboardEvent) => { if (e.code === "Space") { e.preventDefault(); send("toggle"); } };
    window.addEventListener("keydown", onKey);
    return () => { clearInterval(t); window.removeEventListener("keydown", onKey); };
  }, []);

  const pos = !st ? 0 : Math.min(st.durationMs, st.positionMs + (st.isPlaying ? Date.now() - st.at : 0));
  const frac = st && st.durationMs > 0 ? pos / st.durationMs : 0;
  const seek = (e: React.MouseEvent) => {
    const r = bar.current!.getBoundingClientRect();
    send("seek", (e.clientX - r.left) / r.width);
  };

  return (
    <div className="mini">
      {st?.art ? <img className="mini-art" src={st.art} alt="" draggable={false} /> : <div className="mini-art empty"><Icon name="music" size={48} /></div>}
      <div className="mini-top">
        <button className="mini-btn" onClick={() => send("expand")} title="Back to the main window"><Icon name="expand" size={16} /></button>
        <button className="mini-btn" onClick={() => window.tune.mini?.close()} title="Close"><Icon name="close" size={16} /></button>
      </div>
      <div className="mini-bottom">
        <div className="mini-info">
          <div className="mini-text">
            <div className="mini-title">{st?.title ?? "Nothing playing"}</div>
            <div className="mini-artist">{st?.remote ? `Playing on ${st.remote}` : st?.artist ?? ""}</div>
          </div>
          {st?.title && (
            <button className={"mini-btn" + (st.liked ? " accent" : "")} onClick={() => send("like")}
              title={st.liked ? "Remove from Liked Songs" : "Add to Liked Songs"}><Icon name={st.liked ? "check" : "addCircle"} size={18} /></button>
          )}
        </div>
        <div className="mini-progress">
          <span>{fmt(pos)}</span>
          <div className="mini-bar" ref={bar} onClick={seek}><i style={{ width: `${frac * 100}%` }} /></div>
          <span>{fmt(st?.durationMs ?? 0)}</span>
        </div>
        <div className="mini-controls">
          <button className={"mini-btn" + (st?.shuffle ? " accent" : "")} onClick={() => send("shuffle")}
            title={st?.smart ? "Smart Shuffle: on" : st?.shuffle ? "Shuffle: on" : "Shuffle"}><Icon name={st?.smart ? "smartShuffle" : "shuffle"} size={18} /></button>
          <button className="mini-btn" onClick={() => send("previous")} title="Previous"><Icon name="prev" size={22} /></button>
          <button className="mini-play" onClick={() => send("toggle")} title={st?.isPlaying ? "Pause" : "Play"} disabled={!st?.title}>
            <Icon name={st?.isPlaying ? "pause" : "play"} size={22} />
          </button>
          <button className="mini-btn" onClick={() => send("next")} title="Next"><Icon name="next" size={22} /></button>
          <button className={"mini-btn" + (st && st.repeat !== "off" ? " accent" : "")} onClick={() => send("repeat")}
            title="Repeat"><Icon name={st?.repeat === "one" ? "repeatOne" : "repeat"} size={18} /></button>
        </div>
      </div>
    </div>
  );
}
