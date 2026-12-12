import { defineConfig } from "vite";
import react from "@vitejs/plugin-react";

// base "./": the built page is opened from a file inside the app, not from a web server
export default defineConfig({ base: "./", plugins: [react()], build: { outDir: "dist", emptyOutDir: true } });
