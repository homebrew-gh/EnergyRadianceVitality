/** Which server this build talks to: ERV's own (`npm run build:server`), or the relay companion. */
export const SERVER = import.meta.env.VITE_BACKEND === "server";

/** Words that differ between the two. The relay ones go when the relay build does. */
export const words = <T>(relay: T, server: T): T => (SERVER ? server : relay);
