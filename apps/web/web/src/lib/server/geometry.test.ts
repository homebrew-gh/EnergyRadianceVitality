import { describe, expect, it } from "vitest";
import { clock, drawRoute, parts, scaleBar, ticks } from "./geometry";

const at = (lat: number, lon: number, epochSeconds = 0) => ({ lat, lon, epochSeconds });

describe("drawRoute", () => {
  it("keeps the shape true away from the equator, north up and inside the box", () => {
    // About 1 km each way at 60 degrees north, where a degree of longitude is half as long.
    const d = drawRoute([at(60, 10), at(60 + 1000 / 111_320, 10), at(60 + 1000 / 111_320, 10 + 2000 / 111_320)], 400, 300, 20);
    const [a, b, c] = [d.points[0]!, d.points[1]!, d.points[2]!];
    expect(b.y).toBeLessThan(a.y);
    expect(c.x).toBeGreaterThan(b.x);
    expect((c.x - b.x) / (a.y - b.y)).toBeCloseTo(1, 2);
    expect(d.meters).toBeGreaterThan(1990);
    expect(d.meters).toBeLessThan(2010);
    for (const p of d.points) {
      expect(p.x).toBeGreaterThanOrEqual(19.9);
      expect(p.x).toBeLessThanOrEqual(380.1);
      expect(p.y).toBeGreaterThanOrEqual(19.9);
      expect(p.y).toBeLessThanOrEqual(280.1);
    }
  });
  it("keeps a route over the date line in one piece", () => {
    expect(drawRoute([at(0, 179.999), at(0, -179.999)], 400, 300, 20).meters).toBeLessThan(250);
  });
  it("copes with one point, and with none", () => {
    expect(drawRoute([at(1, 1)], 400, 300, 20).points[0]).toMatchObject({ x: 200, y: 150 });
    expect(drawRoute([], 400, 300, 20).points).toEqual([]);
  });
});

it("the scale bar is a round length that fits", () => {
  expect(scaleBar(10, 600, false)).toEqual({ units: 200, label: "2 km" });
  expect(scaleBar(10, 600, true).label).toBe("1 mi");
  expect(scaleBar(0.5, 600, false).label).toBe("100 m");
});
it("a heart rate line is broken where the strap was silent", () => {
  const s = [0, 10, 70, 131, 140].map((epochSeconds) => ({ bpm: 100, epochSeconds }));
  expect(parts(s).map((p) => p.length)).toEqual([3, 2]);
});
it("axis values are round and few, and times read as a clock", () => {
  expect(ticks(97, 163, 4, [10, 20, 50])).toEqual([100, 120, 140, 160]);
  expect([clock(59.6), clock(3725)]).toEqual(["1:00", "1:02:05"]);
});
