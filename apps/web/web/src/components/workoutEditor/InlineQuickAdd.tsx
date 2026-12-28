import { useEffect, useLayoutEffect, useMemo, useRef, useState } from "react";
import clsx from "clsx";
import type {
  CardioCatalogActivity,
  StretchCatalogEntry,
  WeightCatalogExercise,
} from "../../lib/catalog";
import type { OwnedEquipmentItem } from "../../lib/fitnessEquipment";
import {
  filterWeightExercisesForPicker,
  type WeightExercisePickerFilter,
} from "../../lib/weightExerciseAvailability";
import type { LibraryItemKind } from "../LibrarySidebar";

type QuickRow = { kind: LibraryItemKind; id: string; name: string; detail: string };

const MAX_QUICK_ROWS = 12;
const MIN_MENU_WIDTH = 288;

/**
 * Compact inline search-and-add input for a segment footer. Renders its dropdown in a fixed
 * layer so `.card.overflow-hidden` never clips it, and stays focused for rapid multi-adds.
 */
export function InlineQuickAdd({
  kinds,
  placeholder,
  weightCatalog,
  stretchCatalog,
  cardioCatalog,
  ownedEquipment,
  enabledWeightExercisePackIds,
  weightFilter,
  onWeightFilterChange,
  alreadyInSegment,
  onPick,
}: {
  kinds: LibraryItemKind[];
  placeholder: string;
  weightCatalog: WeightCatalogExercise[];
  stretchCatalog: StretchCatalogEntry[];
  cardioCatalog: CardioCatalogActivity[];
  ownedEquipment: OwnedEquipmentItem[];
  enabledWeightExercisePackIds: string[];
  weightFilter: WeightExercisePickerFilter;
  onWeightFilterChange: (filter: WeightExercisePickerFilter) => void;
  alreadyInSegment: ReadonlySet<string>;
  onPick: (kind: LibraryItemKind, id: string) => string | null;
}) {
  const [query, setQuery] = useState("");
  const [open, setOpen] = useState(false);
  const [highlight, setHighlight] = useState(0);
  const [status, setStatus] = useState<{ tone: "ok" | "error"; text: string } | null>(null);
  const [position, setPosition] = useState<{ top: number; left: number; width: number } | null>(null);
  const inputRef = useRef<HTMLInputElement>(null);
  const menuRef = useRef<HTMLDivElement>(null);

  const rows = useMemo((): QuickRow[] => {
    const q = query.trim().toLowerCase();
    const matches = (...fields: string[]) => !q || fields.some((f) => f.toLowerCase().includes(q));
    const out: QuickRow[] = [];
    if (kinds.includes("weight")) {
      const visible = filterWeightExercisesForPicker(
        weightCatalog,
        weightFilter,
        ownedEquipment,
        enabledWeightExercisePackIds,
      );
      for (const ex of visible) {
        if (matches(ex.name, ex.muscleGroup, ex.equipment)) {
          out.push({
            kind: "weight",
            id: ex.id,
            name: ex.name,
            detail: [ex.muscleGroup, ex.equipment].filter(Boolean).join(" · "),
          });
        }
      }
    }
    if (kinds.includes("stretch")) {
      for (const st of stretchCatalog) {
        if (matches(st.name, st.category)) {
          out.push({ kind: "stretch", id: st.id, name: st.name, detail: st.category });
        }
      }
    }
    if (kinds.includes("cardio")) {
      for (const ac of cardioCatalog) {
        if (matches(ac.displayName, ac.section)) {
          out.push({ kind: "cardio", id: ac.id, name: ac.displayName, detail: ac.section });
        }
      }
    }
    if (q) {
      out.sort(
        (a, b) =>
          Number(!a.name.toLowerCase().startsWith(q)) - Number(!b.name.toLowerCase().startsWith(q)),
      );
    }
    return out.slice(0, MAX_QUICK_ROWS);
  }, [
    query,
    kinds,
    weightCatalog,
    weightFilter,
    ownedEquipment,
    enabledWeightExercisePackIds,
    stretchCatalog,
    cardioCatalog,
  ]);

  useEffect(() => setHighlight(0), [query, weightFilter]);

  useLayoutEffect(() => {
    if (!open) return;
    const rect = inputRef.current?.getBoundingClientRect();
    if (!rect) return;
    const width = Math.min(Math.max(rect.width, MIN_MENU_WIDTH), window.innerWidth - 16);
    const left = Math.max(8, Math.min(rect.left, window.innerWidth - width - 8));
    const menuHeight = menuRef.current?.offsetHeight ?? 240;
    const spaceBelow = window.innerHeight - rect.bottom - 8;
    const top =
      spaceBelow < menuHeight && rect.top - 8 > spaceBelow
        ? Math.max(8, rect.top - menuHeight - 4)
        : rect.bottom + 4;
    setPosition({ top, left, width });
  }, [open, rows.length, query, weightFilter]);

  useEffect(() => {
    if (!open) return;
    const onPointer = (event: MouseEvent) => {
      const target = event.target as Node;
      if (!menuRef.current?.contains(target) && !inputRef.current?.contains(target)) {
        setOpen(false);
      }
    };
    const onScroll = (event: Event) => {
      if (menuRef.current?.contains(event.target as Node)) return;
      setOpen(false);
    };
    const onResize = () => setOpen(false);
    document.addEventListener("mousedown", onPointer);
    window.addEventListener("scroll", onScroll, true);
    window.addEventListener("resize", onResize);
    return () => {
      document.removeEventListener("mousedown", onPointer);
      window.removeEventListener("scroll", onScroll, true);
      window.removeEventListener("resize", onResize);
    };
  }, [open]);

  const pick = (row: QuickRow) => {
    const problem = onPick(row.kind, row.id);
    if (problem) {
      setStatus({ tone: "error", text: problem });
      return;
    }
    setStatus({ tone: "ok", text: `Added ${row.name}` });
    setQuery("");
    setHighlight(0);
    setOpen(false);
    inputRef.current?.focus();
  };

  return (
    <div className="flex flex-wrap items-center gap-2">
      <input
        ref={inputRef}
        className="input w-56 py-1 text-xs sm:w-64"
        value={query}
        placeholder={placeholder}
        aria-label={placeholder}
        autoComplete="off"
        onChange={(e) => {
          setQuery(e.target.value);
          setStatus(null);
          setOpen(true);
        }}
        onKeyDown={(e) => {
          if (e.key === "ArrowDown") {
            e.preventDefault();
            if (!open) {
              setOpen(true);
            } else {
              setHighlight((h) => Math.min(h + 1, Math.max(0, rows.length - 1)));
            }
          } else if (e.key === "ArrowUp") {
            if (!open) return;
            e.preventDefault();
            setHighlight((h) => Math.max(h - 1, 0));
          } else if (e.key === "Enter") {
            if (!open || rows.length === 0) return;
            e.preventDefault();
            const row = rows[Math.min(highlight, rows.length - 1)];
            if (row) pick(row);
          } else if (e.key === "Escape") {
            if (!open) return;
            e.preventDefault();
            e.stopPropagation();
            setOpen(false);
          }
        }}
      />
      {status ? (
        <span
          className={clsx("text-xs", status.tone === "error" ? "text-[var(--erv-error)]" : "text-muted")}
          role="status"
        >
          {status.text}
        </span>
      ) : null}
      {open ? (
        <div
          ref={menuRef}
          role="listbox"
          aria-label="Quick add results"
          className="fixed z-50 max-h-72 overflow-y-auto rounded-lg border border-[var(--erv-outline-variant)] bg-[var(--erv-surface)] py-1 shadow-xl"
          style={{
            top: position?.top ?? -9999,
            left: position?.left ?? -9999,
            width: position?.width ?? MIN_MENU_WIDTH,
          }}
        >
          {rows.length === 0 ? (
            <div className="space-y-2 px-3 py-2.5 text-xs text-muted">
              <p>
                {kinds.includes("weight") && weightFilter === "HOME_READY"
                  ? "No match for My Equipment."
                  : "No matching items."}
              </p>
              {kinds.includes("weight") && weightFilter === "HOME_READY" ? (
                <button
                  type="button"
                  className="btn-ghost px-2 py-1 text-xs text-heading"
                  onMouseDown={(e) => e.preventDefault()}
                  onClick={() => onWeightFilterChange("ALL")}
                >
                  No match for My Equipment — Show all exercises
                </button>
              ) : null}
            </div>
          ) : (
            rows.map((row, index) => {
              const inSegment = alreadyInSegment.has(row.id);
              return (
                <button
                  key={`${row.kind}:${row.id}`}
                  type="button"
                  role="option"
                  aria-selected={index === highlight}
                  className={clsx(
                    "flex w-full items-center justify-between gap-2 px-3 py-1.5 text-left text-xs",
                    index === highlight
                      ? "bg-[var(--erv-primary-container)]/60"
                      : "hover:bg-[var(--erv-surface-variant)]",
                  )}
                  onMouseDown={(e) => e.preventDefault()}
                  onMouseMove={() => {
                    if (highlight !== index) setHighlight(index);
                  }}
                  onClick={() => pick(row)}
                >
                  <span className="min-w-0">
                    <span className="block truncate font-medium text-heading">{row.name}</span>
                    {row.detail ? <span className="block truncate text-[11px] text-muted">{row.detail}</span> : null}
                  </span>
                  {inSegment ? <span className="shrink-0 text-[11px] text-muted">In segment</span> : null}
                </button>
              );
            })
          )}
        </div>
      ) : null}
    </div>
  );
}
