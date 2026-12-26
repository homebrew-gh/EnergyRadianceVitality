import { defineWorkspace } from "vitest/config";

// `src` and `test` hold the tests of the app's own code; `tests` runs it against a real ERV server.
export default defineWorkspace([
  { test: { name: "app", include: ["src/**/*.test.{ts,tsx}", "test/**/*.test.ts"] } },
  { test: { name: "server", include: ["tests/**/*.test.{ts,tsx}"], env: { VITE_BACKEND: "server" }, testTimeout: 30_000, hookTimeout: 60_000 } },
]);
