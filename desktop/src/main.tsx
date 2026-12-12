import { StrictMode } from "react";
import { createRoot } from "react-dom/client";
import "./styles.css";

const root = createRoot(document.getElementById("root")!);
// The mini player window loads this same page with #mini. It must not load the player or sign in to Connect
// (that would make a second device), so it gets only the small view.
if (location.hash === "#mini") {
  import("./MiniPlayer").then(({ default: Mini }) => root.render(<StrictMode><Mini /></StrictMode>));
} else {
  import("./App").then(({ default: App }) => root.render(<StrictMode><App /></StrictMode>));
}
