import { useMemo } from "react";
import { api, type AppDataRecord } from "./api";

/**
 * Which reading of each document a page is showing. ERV's own server gets it with a save, so only
 * what the person changed is written and a change made elsewhere meanwhile is noticed.
 */
export function useSeen() {
  return useMemo(() => {
    const seen = new Map<string, string>();
    return {
      loaded: (records: AppDataRecord[], ...tags: string[]) => {
        for (const r of records) if (r.d_tag && tags.includes(r.d_tag)) seen.set(r.d_tag, r.event_id);
      },
      publish: async (d_tag: string, plaintext: string) => {
        const result = await api.publishAppData({ d_tag, plaintext, seen: seen.get(d_tag) });
        seen.set(d_tag, result.event_id);
        return result;
      },
    };
  }, []);
}
