import { readFileSync } from "node:fs";
import { describe, expect, it } from "vitest";
import { bodyOf, entryOf, TYPES, withChange, type Entry } from "./entries";

type Case = { type: string; entry: Entry; body: Entry; sample?: boolean };
const { cases } = JSON.parse(readFileSync(new URL("../../../../../../shared/test-cases/entries.json", import.meta.url), "utf8")) as { cases: Case[] };

describe("the field table", () => {
  it("makes the body the importer makes, for every type", () => {
    for (const c of cases) expect(bodyOf(c.type, c.entry), c.type).toEqual(c.body);
    expect(new Set(cases.map((c) => c.type))).toEqual(new Set(TYPES));
    expect(TYPES).toHaveLength(32);
  });

  it("makes the entry again from the record", () => {
    const fields = (c: Case) => {
      // What a type has no field for is in `extensions` as well, as the server answers.
      const extensions = Object.fromEntries(Object.entries(c.body).filter(([k]) => /[A-Z]/.test(k) || k === "imported"));
      return { ...c.body, id: "server-id", type: c.type, external_id: `client:${c.entry.id}`, extensions };
    };
    for (const c of cases.filter((x) => !x.sample)) expect(entryOf(fields(c)), c.type).toEqual(c.entry);
  });
});

describe("carrying a person's change over", () => {
  it("keeps what the page doesn't know, at every depth", () => {
    const real = { a: 1, hidden: "h", list: [{ id: "1", x: 1, deep: "d" }, { id: "2", x: 2, deep: "e" }], plain: [{ y: 1, z: 9 }] };
    const was = { a: 1, list: [{ id: "1", x: 1 }, { id: "2", x: 2 }], plain: [{ y: 1 }] };
    const now = { a: 2, list: [{ id: "2", x: 5 }, { id: "1", x: 1 }, { id: "3", x: 3 }], plain: [{ y: 7 }] };
    expect(withChange(real, was, now)).toEqual({
      a: 2,
      hidden: "h",
      list: [{ id: "2", x: 5, deep: "e" }, { id: "1", x: 1, deep: "d" }, { id: "3", x: 3 }],
      plain: [{ y: 7, z: 9 }],
    });
  });

  it("takes away what the person took away, and nothing when nothing changed", () => {
    expect(withChange({ a: 1, b: 2, c: 3 }, { a: 1, b: 2 }, { a: 1 })).toEqual({ a: 1, c: 3 });
    const real = { a: 1 };
    expect(withChange(real, { a: 1, b: null }, { a: 1 })).toBe(real);
  });
});
