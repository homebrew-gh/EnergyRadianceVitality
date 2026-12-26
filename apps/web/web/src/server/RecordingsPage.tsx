/** /app/media: every route and heart rate recording the server holds. Body photos stay on the phone's screen. */
import { useState } from "react";
import { SectionHeader } from "../components/FieldLabel";
import { PageHeader } from "../components/PageHeader";
import { recordings, theApp, type Role } from "../lib/server/app";
import { useTrainingHistory } from "../lib/trainingHistoryData";
import { RecordingFigure } from "./RecordingFigure";

const PAGE = 8;
const TABS: [Role | "all", string][] = [["all", "All"], ["gps", "Routes"], ["heart_rate", "Heart rate"]];

export function RecordingsPage() {
  const { reload, loading } = useTrainingHistory();
  const [role, setRole] = useState<Role | "all">("all");
  const [shown, setShown] = useState(PAGE);
  const all = recordings(theApp().store).filter((r) => role === "all" || r.role === role);
  return (
    <div className="space-y-6">
      <PageHeader
        title="Media"
        description="The routes and heart rate recordings of your sessions, drawn from the full recordings. Body photos are private and only shown on your phone."
        actions={
          <button type="button" className="btn-ghost text-sm" disabled={loading} onClick={() => void reload(true)}>
            Refresh
          </button>
        }
      />
      <div className="flex flex-wrap items-center gap-2">
        {TABS.map(([id, label]) => (
          <button
            key={id}
            type="button"
            aria-pressed={role === id}
            className={`${role === id ? "btn-primary" : "btn-ghost"} text-sm`}
            onClick={() => {
              setRole(id);
              setShown(PAGE);
            }}
          >
            {label}
          </button>
        ))}
        <span className="text-sm text-muted">{all.length === 1 ? "1 recording" : `${all.length} recordings`}</span>
      </div>
      {all.length === 0 ? (
        <section className="card space-y-2 p-5">
          <SectionHeader>No Recordings Yet</SectionHeader>
          <p className="text-sm text-muted">Record a session with GPS or a heart rate strap on your phone. It shows here once it is on the server.</p>
        </section>
      ) : (
        <section className="grid gap-4 lg:grid-cols-2">
          {all.slice(0, shown).map((r) => (
            <article key={`${r.recordId}-${r.role}`} className="card space-y-2 p-3">
              <p className="text-sm text-muted">{r.date ? new Date(`${r.date}T12:00:00`).toLocaleDateString(undefined, { dateStyle: "medium" }) : "No date"}</p>
              <RecordingFigure recording={r} />
            </article>
          ))}
        </section>
      )}
      {all.length > shown ? (
        <button type="button" className="btn-ghost text-sm" onClick={() => setShown((n) => n + PAGE)}>
          Show more
        </button>
      ) : null}
    </div>
  );
}
