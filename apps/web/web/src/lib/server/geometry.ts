/** Drawing a route and a heart rate line without asking any map service where the person was. */
import type { GpsPoint, HeartSample } from "./app";

export type Drawn = { points: { x: number; y: number; at: number }[]; meters: number; metersPerUnit: number };

const M = 111_320;

/** North up, true to shape, centred in a box of `w` by `h` with `pad` around it. */
export function drawRoute(gps: GpsPoint[], w: number, h: number, pad: number): Drawn {
  const mid = gps.reduce((n, p) => n + p.lat, 0) / Math.max(1, gps.length);
  const squeeze = Math.cos((mid * Math.PI) / 180);
  const lon0 = gps[0]?.lon ?? 0;
  // The short way round, so a route over the date line stays in one piece.
  const flat = gps.map((p) => ({ x: ((((p.lon - lon0 + 540) % 360) + 360) % 360 - 180) * squeeze * M, y: -p.lat * M, at: p.epochSeconds }));
  const [xs, ys] = [flat.map((p) => p.x), flat.map((p) => p.y)];
  const range = (v: number[]) => v.reduce(([a, b], n) => [Math.min(a, n), Math.max(b, n)] as [number, number], [Infinity, -Infinity] as [number, number]);
  const [[x0, x1], [y0, y1]] = [range(xs), range(ys)];
  const metersPerUnit = Math.max((x1 - x0) / (w - 2 * pad), (y1 - y0) / (h - 2 * pad), 0.05) || 1;
  const points = flat.map((p) => ({ x: w / 2 + (p.x - (x0 + x1) / 2) / metersPerUnit, y: h / 2 + (p.y - (y0 + y1) / 2) / metersPerUnit, at: p.at }));
  const meters = flat.slice(1).reduce((n, p, i) => n + Math.hypot(p.x - flat[i]!.x, p.y - flat[i]!.y), 0);
  return { points, meters, metersPerUnit };
}

/** A round length for the scale bar, at most a third of the picture. */
export function scaleBar(metersPerUnit: number, w: number, miles: boolean): { units: number; label: string } {
  const most = (metersPerUnit * w) / 3;
  const [unit, name] = miles ? (most >= 320 ? [1609.344, "mi"] : [0.3048, "ft"]) : most >= 1000 ? [1000, "km"] : [1, "m"];
  const steps = [0.2, 0.5, 1, 2, 5, 10, 20, 50, 100, 200, 500, 1000];
  const n = [...steps].reverse().find((s) => s * unit <= most) ?? steps[0]!;
  return { units: (n * unit) / metersPerUnit, label: `${n} ${name}` };
}

/** Parts of the line, broken where the strap sent nothing for over a minute. */
export function parts(samples: HeartSample[], gap = 60): HeartSample[][] {
  const out: HeartSample[][] = [];
  samples.forEach((s, i) => {
    if (i === 0 || s.epochSeconds - samples[i - 1]!.epochSeconds > gap) out.push([]);
    out[out.length - 1]!.push(s);
  });
  return out;
}

/** Round values for an axis over `low` to `high`. */
export function ticks(low: number, high: number, most: number, steps: number[]): number[] {
  const step = steps.find((s) => (high - low) / s <= most) ?? steps[steps.length - 1]!;
  const out: number[] = [];
  for (let v = Math.ceil(low / step) * step; v <= high; v += step) out.push(v);
  return out;
}

export const clock = (seconds: number) => {
  const s = Math.max(0, Math.round(seconds));
  const [h, m, r] = [Math.floor(s / 3600), Math.floor((s % 3600) / 60), s % 60];
  return h ? `${h}:${String(m).padStart(2, "0")}:${String(r).padStart(2, "0")}` : `${m}:${String(r).padStart(2, "0")}`;
};
