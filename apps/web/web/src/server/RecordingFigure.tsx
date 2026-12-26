/** A whole recording from the server: the route a person took, or their heart rate over time. */
import { useEffect, useId, useMemo, useState, type ReactNode } from "react";
import { series, type GpsPoint, type HeartSample, type Recording, type Series } from "../lib/server/app";
import { clock, drawRoute, parts, scaleBar, ticks } from "../lib/server/geometry";
import { useWeightLoadUnit } from "../lib/weightLoadUnit";

const W = 640;

export function RecordingFigure({ recording }: { recording: Recording }) {
  const [state, setState] = useState<{ data?: Series<unknown>; error?: string }>({});
  const { recordId, role } = recording;
  useEffect(() => {
    let gone = false;
    setState({});
    series<unknown>(recording).then(
      (data) => !gone && setState({ data }),
      (e: unknown) => !gone && setState({ error: e instanceof Error ? e.message : "Could not load the recording." }),
    );
    return () => {
      gone = true;
    };
    // The list is made anew on every load; the recording is the same one.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [recordId, role]);

  if (state.error) return <Frame title={role === "gps" ? "Route" : "Heart Rate"}><p className="p-4 text-xs text-error">{state.error}</p></Frame>;
  if (!state.data) return <Frame title={role === "gps" ? "Route" : "Heart Rate"}><p className="p-4 text-xs text-muted">Loading…</p></Frame>;
  return role === "gps" ? <Route data={state.data as Series<GpsPoint>} /> : <HeartRate data={state.data as Series<HeartSample>} />;
}

function Frame({ title, detail, children }: { title: string; detail?: string; children: ReactNode }) {
  return (
    <figure className="overflow-hidden rounded-xl border border-[var(--erv-outline-variant)] bg-[var(--erv-surface)]">
      <figcaption className="flex flex-wrap items-baseline justify-between gap-2 px-3 pt-2 text-xs">
        <span className="font-semibold text-heading">{title}</span>
        {detail ? <span className="text-muted">{detail}</span> : null}
      </figcaption>
      {children}
    </figure>
  );
}

const counted = (s: Series<unknown>, of: string) =>
  s.items.length < s.item_count ? `${s.items.length.toLocaleString()} of ${s.item_count.toLocaleString()} ${of}` : `${s.item_count.toLocaleString()} ${of}`;

/** Where in the drawing the pointer is, in the drawing's own units. */
const at = (e: React.PointerEvent<SVGSVGElement>, h: number) => {
  const box = e.currentTarget.getBoundingClientRect();
  return { x: ((e.clientX - box.left) / box.width) * W, y: ((e.clientY - box.top) / box.height) * h };
};

function Route({ data }: { data: Series<GpsPoint> }) {
  const H = 400;
  const [unit] = useWeightLoadUnit();
  const miles = unit === "LB";
  const drawn = useMemo(() => drawRoute(data.items, W, H, 28), [data]);
  const line = useMemo(() => drawn.points.map((p) => `${p.x.toFixed(1)},${p.y.toFixed(1)}`).join(" "), [drawn]);
  const [near, setNear] = useState<number | null>(null);
  const bar = scaleBar(drawn.metersPerUnit, W, miles);
  const [first, last] = [drawn.points[0], drawn.points[drawn.points.length - 1]];
  if (!first || !last) return <Frame title="Route"><p className="p-4 text-xs text-muted">This route has no points in it.</p></Frame>;
  const spot = near === null ? null : drawn.points[near]!;
  const long = miles ? `${(drawn.meters / 1609.344).toFixed(2)} mi` : `${(drawn.meters / 1000).toFixed(2)} km`;
  return (
    <Frame title="Route" detail={spot ? `${clock(spot.at - first.at)} after the start` : `${long} along the line · ${counted(data, "points")}`}>
      <svg
        viewBox={`0 0 ${W} ${H}`}
        className="block w-full touch-pan-y"
        role="img"
        aria-label={`Route, ${long} along the line, north up`}
        onPointerMove={(e) => {
          const p = at(e, H);
          let best = 0;
          drawn.points.forEach((q, i) => {
            const b = drawn.points[best]!;
            if ((q.x - p.x) ** 2 + (q.y - p.y) ** 2 < (b.x - p.x) ** 2 + (b.y - p.y) ** 2) best = i;
          });
          setNear(best);
        }}
        onPointerLeave={() => setNear(null)}
      >
        <polyline points={line} fill="none" stroke="var(--erv-primary)" strokeWidth={3} strokeLinejoin="round" strokeLinecap="round" />
        <circle cx={first.x} cy={first.y} r={6} fill="var(--erv-surface)" stroke="var(--erv-heading)" strokeWidth={3} />
        <circle cx={last.x} cy={last.y} r={6} fill="var(--erv-heading)" stroke="var(--erv-surface)" strokeWidth={2} />
        {spot ? <circle cx={spot.x} cy={spot.y} r={6} fill="var(--erv-primary)" stroke="var(--erv-surface)" strokeWidth={2} /> : null}
        <g transform={`translate(16 ${H - 16})`} fill="var(--erv-on-surface-variant)" fontSize={14}>
          <path d={`M0 -6V0H${bar.units}V-6`} fill="none" stroke="var(--erv-on-surface-variant)" />
          <text x={bar.units + 8} y={2}>{bar.label}</text>
        </g>
        <g transform={`translate(${W - 200} ${H - 16})`} fill="var(--erv-on-surface-variant)" fontSize={14}>
          <circle cx={0} cy={-4} r={5} fill="var(--erv-surface)" stroke="var(--erv-heading)" strokeWidth={2.5} />
          <text x={12} y={1}>Start</text>
          <circle cx={66} cy={-4} r={5} fill="var(--erv-heading)" />
          <text x={78} y={1}>Finish</text>
          <text x={148} y={1}>N ↑</text>
        </g>
      </svg>
    </Frame>
  );
}

function HeartRate({ data }: { data: Series<HeartSample> }) {
  const [H, left, right, top, bottom] = [260, 40, 14, 14, 28];
  const clip = useId();
  const samples = data.items;
  const [near, setNear] = useState<number | null>(null);
  const view = useMemo(() => {
    if (samples.length === 0) return null;
    const t0 = samples[0]!.epochSeconds;
    const span = Math.max(1, samples[samples.length - 1]!.epochSeconds - t0);
    let [low, high, sum] = [Infinity, -Infinity, 0];
    for (const s of samples) [low, high, sum] = [Math.min(low, s.bpm), Math.max(high, s.bpm), sum + s.bpm];
    const [y0, y1] = [Math.floor((low - 5) / 10) * 10, Math.ceil((high + 5) / 10) * 10];
    const x = (s: { epochSeconds: number }) => left + ((s.epochSeconds - t0) / span) * (W - left - right);
    const y = (bpm: number) => top + ((y1 - bpm) / (y1 - y0)) * (H - top - bottom);
    const lines = parts(samples).map((p) => p.map((s) => `${x(s).toFixed(1)},${y(s.bpm).toFixed(1)}`).join(" "));
    return {
      t0, span, x, y, lines, avg: Math.round(sum / samples.length), high, low,
      up: ticks(y0, y1, 5, [10, 20, 40, 50]),
      along: ticks(0, span, 6, [10, 30, 60, 120, 300, 600, 900, 1800, 3600, 7200, 14400]),
    };
  }, [samples, H, left, right, top, bottom]);
  if (!view) return <Frame title="Heart Rate"><p className="p-4 text-xs text-muted">This recording has no readings in it.</p></Frame>;
  const spot = near === null ? null : samples[near]!;
  const text = `${view.avg} bpm average, ${view.low} to ${view.high}`;
  return (
    <Frame title="Heart Rate" detail={spot ? `${spot.bpm} bpm at ${clock(spot.epochSeconds - view.t0)}` : `${text} · ${counted(data, "readings")}`}>
      <svg
        viewBox={`0 0 ${W} ${H}`}
        className="block w-full touch-pan-y"
        role="img"
        aria-label={`Heart rate over ${clock(view.span)}: ${text}`}
        onPointerMove={(e) => {
          const t = view.t0 + ((at(e, H).x - left) / (W - left - right)) * view.span;
          let [a, b] = [0, samples.length - 1];
          while (b - a > 1) {
            const m = (a + b) >> 1;
            if (samples[m]!.epochSeconds < t) a = m;
            else b = m;
          }
          setNear(Math.abs(samples[a]!.epochSeconds - t) < Math.abs(samples[b]!.epochSeconds - t) ? a : b);
        }}
        onPointerLeave={() => setNear(null)}
      >
        <clipPath id={clip}>
          <rect x={left} y={0} width={W - left - right + 4} height={H} />
        </clipPath>
        <g fontSize={13} fill="var(--erv-on-surface-variant)">
          {view.up.map((v) => (
            <g key={v}>
              <line x1={left} x2={W - right} y1={view.y(v)} y2={view.y(v)} stroke="var(--erv-outline-variant)" strokeWidth={1} />
              <text x={left - 6} y={view.y(v) + 4} textAnchor="end">{v}</text>
            </g>
          ))}
          {view.along.map((s) => (
            <text key={s} x={view.x({ epochSeconds: view.t0 + s })} y={H - 8} textAnchor={s === 0 ? "start" : view.span - s < view.span / 20 ? "end" : "middle"}>
              {clock(s)}
            </text>
          ))}
        </g>
        <g clipPath={`url(#${clip})`}>
          {view.lines.map((l, i) => (
            <polyline key={i} points={l} fill="none" stroke="var(--erv-primary)" strokeWidth={2} strokeLinejoin="round" strokeLinecap="round" />
          ))}
        </g>
        {spot ? (
          <>
            <line x1={view.x(spot)} x2={view.x(spot)} y1={top} y2={H - bottom} stroke="var(--erv-on-surface-variant)" strokeWidth={1} />
            <circle cx={view.x(spot)} cy={view.y(spot.bpm)} r={5} fill="var(--erv-primary)" stroke="var(--erv-surface)" strokeWidth={2} />
          </>
        ) : null}
      </svg>
    </Frame>
  );
}
