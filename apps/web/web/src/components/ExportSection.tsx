import { useState } from "react";
import { api } from "../lib/api";
import {
  collectBrowserStorage,
  exportCountRows,
  exportNotes,
  readExportManifest,
  saveDownload,
  type ExportManifest,
} from "../lib/exportData";
import { mediaSourceLabel } from "../lib/mediaLibrary";

type Result = { fileName: string; manifest: ExportManifest | null };

/** Settings → "Export everything": one zip of all ERV data on the relays and in this browser. */
export function ExportSection() {
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [result, setResult] = useState<Result | null>(null);

  const onExport = async () => {
    setBusy(true);
    setError(null);
    setResult(null);
    try {
      const { fileName, buffer } = await api.exportEverything(collectBrowserStorage());
      saveDownload(buffer, fileName);
      setResult({ fileName, manifest: readExportManifest(new Uint8Array(buffer)) });
    } catch (err) {
      setError(err instanceof Error ? err.message : "Could not export.");
    } finally {
      setBusy(false);
    }
  };

  return (
    <section className="card p-5 space-y-3">
      <h3 className="font-semibold text-heading">Export everything</h3>
      <p className="text-sm text-muted">
        Downloads one zip with every ERV record on every relay above, exactly as stored and
        decrypted, the pictures in your media library, and the unpublished workout drafts in this
        browser. It only reads: nothing on your relays or phone changes. Full GPS routes and heart
        rate are only on your phone, so run the phone&apos;s own export too.
      </p>
      <p className="text-sm text-error">
        The zip is sensitive. It holds your health data and body photos, not encrypted. Keep it
        somewhere private, and don&apos;t email it or upload it anywhere.
      </p>
      <button type="button" className="btn-primary" disabled={busy} onClick={() => void onExport()}>
        {busy ? "Exporting… (this can take a few minutes)" : "Export everything"}
      </button>
      {error ? (
        <p className="text-sm text-error" role="alert">
          {error}
        </p>
      ) : null}
      {result ? <ExportResult {...result} /> : null}
    </section>
  );
}

function ExportResult({ fileName, manifest }: Result) {
  const saved = (
    <p className="break-all">
      Saved <span className="font-mono">{fileName}</span>.
    </p>
  );
  if (!manifest) {
    return (
      <div className="space-y-3 text-sm">
        {saved}
        <p className="text-error" role="alert">
          The zip downloaded, but its manifest could not be read here. Open manifest.json in the zip
          to check it.
        </p>
      </div>
    );
  }
  const { files } = manifest;
  return (
    <div className="space-y-3 text-sm">
      {saved}
      {manifest.complete ? (
        <p className="text-[var(--erv-success)]" role="status">
          Complete: every relay was read fully, every record decrypted and every file checked.
        </p>
      ) : (
        <div className="text-error space-y-1" role="alert">
          <p>Marked incomplete. Check these before relying on this export:</p>
          <ul className="list-disc pl-5 break-words">
            {manifest.problems.map((problem) => (
              <li key={problem}>{problem}</li>
            ))}
          </ul>
        </div>
      )}
      <table className="w-full text-left">
        <thead className="text-muted">
          <tr>
            <th className="font-normal py-1">Type</th>
            <th className="font-normal py-1">Days</th>
            <th className="font-normal py-1 text-right">Count</th>
            <th className="font-normal py-1 text-right">Unreadable</th>
          </tr>
        </thead>
        <tbody>
          {exportCountRows(manifest).map((row) => (
            <tr key={row.type} className="border-t border-[var(--erv-outline-variant)]">
              <td className="py-1">{row.label}</td>
              <td className="py-1 text-muted">{row.days}</td>
              <td className="py-1 text-right font-mono">{row.count}</td>
              <td className={`py-1 text-right font-mono ${row.unreadable > 0 ? "text-error" : ""}`}>
                {row.unreadable}
              </td>
            </tr>
          ))}
        </tbody>
      </table>
      <div className="text-muted space-y-1">
        <p>
          {files.exported} of {files.listed} media files exported
          {files.exported > 0
            ? ` (${Object.entries(files.by_source)
                .map(([source, n]) => `${mediaSourceLabel(source)}: ${n}`)
                .join(", ")})`
            : ""}
          .
        </p>
        {files.missing.map((file, index) => (
          <p key={index} className="text-error break-words">
            {mediaSourceLabel(file.source ?? "unknown")} {file.date ?? ""}: {file.reason}
          </p>
        ))}
        <p>
          {manifest.counts.raw_events} relay events (all versions) from {manifest.relays.length}{" "}
          relay{manifest.relays.length === 1 ? "" : "s"}.
        </p>
        {exportNotes(manifest).map((note) => (
          <p key={note}>{note}</p>
        ))}
      </div>
    </div>
  );
}
