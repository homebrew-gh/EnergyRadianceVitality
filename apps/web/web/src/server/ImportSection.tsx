/** Bringing in the phone's and the relays' exports: check them, read the report, then import. */
import { useState } from "react";
import { headline, incomplete, looks, runImport, upload, type ImportReport } from "../lib/server/imports";
import { useTraining } from "../lib/trainingData";
import { ActionForm, Field } from "./forms";

const NAMES: Record<string, string> = { phone: "the phone export", relay: "the relay export" };

export function ImportSection() {
  const { reload } = useTraining();
  const [files, setFiles] = useState<{ phone: File | null; relay: File | null }>({ phone: null, relay: null });
  const [sent, setSent] = useState<{ phone?: string; relay?: string }>({});
  const [progress, setProgress] = useState<string | null>(null);
  const [report, setReport] = useState<ImportReport | null>(null);
  const [accept, setAccept] = useState(false);
  const ready = report?.dry_run === true && report.status === "ok";
  const missing = report ? incomplete(report) : [];
  const pick = (k: "phone" | "relay") => (e: React.ChangeEvent<HTMLInputElement>) => {
    setFiles((f) => ({ ...f, [k]: e.target.files?.[0] ?? null }));
    setSent((s) => ({ ...s, [k]: undefined }));
    setReport(null);
    setAccept(false);
  };
  const run = async () => {
    const ids = { ...sent };
    try {
      for (const k of ["phone", "relay"] as const) {
        const file = files[k];
        if (!file || ids[k]) continue;
        ids[k] = await upload(file, (share) => setProgress(`Sending ${NAMES[k]}: ${Math.round(share * 100)}%`));
        setSent({ ...ids });
      }
      setProgress("Reading them. A long history can take a few minutes.");
      const next = await runImport(ids.phone!, ids.relay ?? null, !ready, accept ? ["phone", "relay"] : []);
      setReport(next);
      if (!next.dry_run && next.status === "ok") {
        setSent({});
        await reload(true);
      }
    } finally {
      setProgress(null);
    }
  };
  return (
    <section className="card space-y-3 p-5">
      <div>
        <h3 className="font-semibold text-heading">Import</h3>
        <p className="mt-1 text-sm text-muted">
          Bring in the zips from “Export everything” on your phone and in the old web app. Check them first: that changes nothing, and shows what would happen. Importing the same zips twice adds
          nothing.
        </p>
      </div>
      <Field id="import-phone" label="Phone export">
        <input id="import-phone" type="file" accept=".zip,application/zip" className="block w-full text-sm" onChange={pick("phone")} />
      </Field>
      <Field id="import-relay" label="Relay export" hint="Optional.">
        <input id="import-relay" type="file" accept=".zip,application/zip" className="block w-full text-sm" onChange={pick("relay")} />
      </Field>
      <ActionForm key={ready ? "import" : "check"} label={ready ? "Import now" : "Check the exports"} busyLabel={progress ?? "Working…"} disabled={!files.phone} run={run}>
        {report ? <Report report={report} /> : null}
        {report?.why === "incomplete" && missing.length ? (
          <label className="flex items-start gap-2 text-sm">
            <input type="checkbox" className="mt-1" checked={accept} onChange={(e) => setAccept(e.target.checked)} />
            <span>Go on with what {missing.map((k) => NAMES[k]).join(" and ")} holds. What is missing from it won&apos;t be here.</span>
          </label>
        ) : null}
      </ActionForm>
    </section>
  );
}

function Report({ report }: { report: ImportReport }) {
  const problems = [...(report.counts_off ?? []), ...(["phone", "relay"] as const).flatMap((k) => (report[k]?.problems ?? []).map((p) => `${NAMES[k]}: ${p}`))];
  return (
    <div className="space-y-3 rounded-card border border-[var(--erv-outline-variant)] p-3 text-sm">
      <p role="status" className={report.status === "ok" ? "font-medium" : "text-error"}>
        {headline(report)}
      </p>
      {problems.length ? (
        <ul className="list-disc space-y-1 pl-5">
          {problems.map((p) => (
            <li key={p}>{p}</li>
          ))}
        </ul>
      ) : null}
      {[["From the phone", report.types], ["From the relays", report.relay_types]].map(([title, types]) =>
        types && Object.keys(types).length ? (
          <div key={title as string} className="overflow-x-auto">
            <table className="w-full text-left">
              <caption className="pb-1 text-left font-medium">{title as string}</caption>
              <thead className="text-muted">
                <tr>
                  <th className="font-normal">Records</th>
                  <th className="pr-3 text-right font-normal">In the export</th>
                  <th className="font-normal">What happened</th>
                </tr>
              </thead>
              <tbody>
                {Object.entries(types as NonNullable<ImportReport["types"]>).map(([type, t]) => (
                  <tr key={type} className="border-t border-[var(--erv-outline-variant)] align-top">
                    <td className="py-1 pr-2">{type.replace(/_/g, " ")}</td>
                    <td className="py-1 pr-3 text-right">{t.in_export}</td>
                    <td className="py-1">
                      {Object.entries(t.outcomes)
                        .map(([k, n]) => `${n} ${k.replace(/_/g, " ")}`)
                        .join(", ")}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        ) : null,
      )}
      {looks(report).map(({ key, title, lines }) => (
        <details key={key}>
          <summary className="cursor-pointer">
            {title}: {lines.length}
          </summary>
          <ul className="mt-1 break-words text-xs text-muted">
            {lines.map((l, i) => (
              <li key={i}>{l}</li>
            ))}
          </ul>
        </details>
      ))}
    </div>
  );
}
