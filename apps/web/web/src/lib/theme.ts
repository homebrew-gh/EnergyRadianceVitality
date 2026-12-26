/** Light or dark, chosen in this browser. `system` follows the device. */
import { useSyncExternalStore } from "react";

export type Theme = "light" | "dark" | "system";
const KEY = "erv-theme";
const listeners = new Set<() => void>();
const device = () => window.matchMedia("(prefers-color-scheme: dark)");

/** What was chosen when the browser won't store it. */
let unstored: Theme = "light";

export function readTheme(): Theme {
  try {
    const kept = window.localStorage.getItem(KEY);
    return kept === "dark" || kept === "system" || kept === "light" ? kept : unstored;
  } catch {
    return unstored;
  }
}

export const isDark = () => readTheme() === "dark" || (readTheme() === "system" && device().matches);

function apply() {
  document.documentElement.classList.toggle("dark", isDark());
  listeners.forEach((l) => l());
}

export function setTheme(theme: Theme) {
  unstored = theme;
  try {
    window.localStorage.setItem(KEY, theme);
  } catch {
    // Private windows can refuse storage; the choice lasts until the page is closed.
  }
  apply();
}

/** Before the first page is drawn. Follows the device, and a change made in another tab. */
export function startTheme() {
  apply();
  device().addEventListener("change", apply);
  window.addEventListener("storage", (e) => {
    if (e.key === KEY) apply();
  });
}

const subscribe = (l: () => void) => {
  listeners.add(l);
  return () => void listeners.delete(l);
};

export function useTheme() {
  return { theme: useSyncExternalStore(subscribe, readTheme), dark: useSyncExternalStore(subscribe, isDark) };
}
