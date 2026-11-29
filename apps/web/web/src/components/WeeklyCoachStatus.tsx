import { Link } from "react-router-dom";
import { useWeeklyCoach } from "../lib/coachWeeklyData";

/** Small corner note while the automatic weekly coach update runs, and when it finishes. */
export function WeeklyCoachStatus() {
  const { status, dismissStatus } = useWeeklyCoach();
  if (status.phase === "idle" || !status.automatic) return null;
  const tone =
    status.phase === "error" ? "text-error" : status.phase === "done" ? "text-success" : "text-heading";
  return (
    <div
      className="card fixed bottom-4 right-4 z-30 flex max-w-sm items-start gap-3 p-3 text-sm shadow-lg"
      role="status"
    >
      <div className="min-w-0 space-y-1">
        <p className={tone}>{status.message}</p>
        {status.phase !== "running" ? (
          <Link to="/app/progress" className="text-xs font-semibold text-primary" onClick={dismissStatus}>
            Open Progress
          </Link>
        ) : null}
      </div>
      {status.phase !== "running" ? (
        <button
          type="button"
          className="btn-ghost px-2 py-1 text-xs"
          aria-label="Dismiss"
          onClick={dismissStatus}
        >
          Close
        </button>
      ) : null}
    </div>
  );
}
