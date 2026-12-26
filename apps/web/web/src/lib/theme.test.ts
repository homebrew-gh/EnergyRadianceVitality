import { afterEach, beforeEach, expect, it, vi } from "vitest";

let kept: Map<string, string>;
let deviceDark: boolean;
let dark: boolean;
let heard: Record<string, (e?: unknown) => void>;
beforeEach(() => {
  vi.resetModules();
  [kept, deviceDark, dark, heard] = [new Map(), false, false, {}];
  vi.stubGlobal("window", {
    localStorage: { getItem: (k: string) => kept.get(k) ?? null, setItem: (k: string, v: string) => void kept.set(k, v) },
    matchMedia: () => ({ get matches() { return deviceDark; }, addEventListener: (_: string, l: () => void) => void (heard.device = l) }),
    addEventListener: (_: string, l: () => void) => void (heard.storage = l),
  });
  vi.stubGlobal("document", { documentElement: { classList: { toggle: (_: string, on: boolean) => void (dark = on) } } });
});
afterEach(() => vi.unstubAllGlobals());

it("starts light, and remembers dark", async () => {
  const t = await import("./theme");
  deviceDark = true;
  t.startTheme();
  expect(dark).toBe(false);
  t.setTheme("dark");
  expect(dark).toBe(true);
  vi.resetModules();
  dark = false;
  (await import("./theme")).startTheme();
  expect(dark).toBe(true);
});

it("follows the device, and another tab", async () => {
  const t = await import("./theme");
  t.startTheme();
  t.setTheme("system");
  expect(dark).toBe(false);
  deviceDark = true;
  heard.device!();
  expect(dark).toBe(true);
  kept.set("erv-theme", "light");
  heard.storage!({ key: "erv-theme" });
  expect(dark).toBe(false);
});

it("still switches when the browser stores nothing", async () => {
  (window as unknown as { localStorage: unknown }).localStorage = { getItem: () => { throw new Error("no"); }, setItem: () => { throw new Error("no"); } };
  const t = await import("./theme");
  t.setTheme("dark");
  expect([dark, t.isDark()]).toEqual([true, true]);
});
