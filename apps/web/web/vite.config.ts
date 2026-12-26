import { defineConfig } from "vite";
import react from "@vitejs/plugin-react";

// `VITE_BACKEND=server` is the app on ERV's own server (server/); without it, the relay companion.
const server = process.env.VITE_BACKEND === "server";

export default defineConfig({
  plugins: [react()],
  server: {
    port: 5173,
    proxy: {
      "/api": {
        target: process.env.ERV_API ?? (server ? "http://127.0.0.1:8080" : "http://127.0.0.1:3000"),
        changeOrigin: false,
      },
    },
  },
  build: {
    outDir: server ? "dist-server" : "dist",
    sourcemap: false,
    target: "es2022",
  },
});
