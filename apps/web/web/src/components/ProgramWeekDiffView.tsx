import clsx from "clsx";
import { SectionHeader } from "./FieldLabel";
import type { ProgramDayDiffEntry, ProgramDayDiffRow } from "../lib/programProposalCheck";

function DayStatusChip({ status }: { status: ProgramDayDiffRow["status"] }) {
  if (status === "same") return null;
  const label = status === "added" ? "Added" : status === "removed" ? "Removed" : "Changed";
  return (
    <span
      className={clsx(
        "rounded-pill px-2 py-0.5 text-xs font-medium",
        status === "removed" ? "text-error" : "bg-[var(--erv-primary-container)]/60 text-heading",
      )}
    >
      {label}
    </span>
  );
}

function DayEntries({ entries }: { entries: ProgramDayDiffEntry[] }) {
  if (entries.length === 0) {
    return <p className="text-xs italic text-muted">Rest day</p>;
  }
  return (
    <ul className="space-y-1">
      {entries.map((entry, idx) => (
        <li key={`${entry.workoutId ?? entry.title}-${idx}`} className="text-xs">
          <span className={clsx("font-medium", entry.isMissing ? "text-error" : "text-heading")}>
            {entry.title}
          </span>
          {entry.isPendingDraft ? (
            <span className="ml-1.5 rounded-pill bg-[var(--erv-primary-container)]/50 px-1.5 py-0.5 text-[10px] font-medium text-heading">
              Pending workout draft
            </span>
          ) : null}
          {entry.notes ? <span className="block text-muted">{entry.notes}</span> : null}
        </li>
      ))}
    </ul>
  );
}

export function ProgramWeekDiffView({
  rows,
  comparing,
  currentLabel = "Current week",
  incomingLabel = "Proposed week",
  title,
  subtitle,
}: {
  rows: ProgramDayDiffRow[];
  comparing: boolean;
  currentLabel?: string;
  incomingLabel?: string;
  title?: string;
  subtitle?: string;
}) {
  return (
    <section className="space-y-3 rounded-card border border-[var(--erv-outline-variant)] p-3">
      {title || subtitle ? (
        <div>
          {title ? <h4 className="font-semibold text-heading">{title}</h4> : null}
          {subtitle ? <p className="text-sm text-muted">{subtitle}</p> : null}
        </div>
      ) : null}
      <div className="space-y-2">
        {comparing ? (
          <div className="hidden gap-3 px-2 md:grid md:grid-cols-[7rem_1fr_1fr]">
            <SectionHeader>Day</SectionHeader>
            <SectionHeader>{currentLabel}</SectionHeader>
            <SectionHeader>{incomingLabel}</SectionHeader>
          </div>
        ) : null}
        {rows.map((row) => (
          <div
            key={row.dayOfWeek}
            className={clsx(
              "grid gap-2 rounded-card border border-[var(--erv-outline-variant)] bg-[var(--erv-input-bg)] p-2.5",
              comparing ? "md:grid-cols-[7rem_1fr_1fr]" : "md:grid-cols-[7rem_1fr]",
            )}
          >
            <div className="flex items-center justify-between gap-2 md:flex-col md:items-start md:justify-start">
              <span className="text-sm font-semibold text-heading">{row.label}</span>
              <DayStatusChip status={row.status} />
            </div>
            {comparing ? (
              <div>
                <SectionHeader className="mb-1 text-[11px] font-semibold text-muted md:hidden">
                  {currentLabel}
                </SectionHeader>
                <DayEntries entries={row.current} />
              </div>
            ) : null}
            <div>
              {comparing ? (
                <SectionHeader className="mb-1 text-[11px] font-semibold text-muted md:hidden">
                  {incomingLabel}
                </SectionHeader>
              ) : null}
              <DayEntries entries={row.incoming} />
            </div>
          </div>
        ))}
      </div>
    </section>
  );
}
