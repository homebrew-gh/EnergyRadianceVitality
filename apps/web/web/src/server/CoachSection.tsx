/** Who coaches you: the server's AI service, an agent of your own, or nobody; and the agents' keys. */
import { useCallback, useEffect, useState } from "react";
import { AiSettingsPanel } from "../components/AiSettingsPanel";
import { FieldLabel, SectionHeader } from "../components/FieldLabel";
import { api, type CoachChoice } from "../lib/api";
import { agents, chooseCoach, makeAgent, removeAgent, setHeartRate, type Agent } from "../lib/server/agents";
import { ActionForm, Field } from "./forms";
import { useHousehold } from "./SessionContext";

const CHOICES: { id: CoachChoice; label: string; detail: string }[] = [
  { id: "MAPLE", label: "Maple", detail: "ERV asks it when you do, and shows you what it sends first. It also writes the weekly update." },
  { id: "AGENT", label: "Your own agent", detail: "An agent on another computer reads your training with a key you make below, and proposes reviews and changes. ERV sends nothing to Maple for you." },
  { id: "OFF", label: "Off", detail: "ERV sends nothing to Maple for you. An agent key you made keeps working until you remove it." },
];
const said = (e: unknown) => (e instanceof Error ? e.message : String(e));
const day = (utc: string) => new Date(utc).toLocaleDateString(undefined, { month: "short", day: "numeric", year: "numeric" });

export function CoachSection() {
  const [coach, setCoach] = useState<CoachChoice | null>(null);
  const [error, setError] = useState<string | null>(null);
  useEffect(() => {
    api.getAiSettings().then((s) => setCoach(s.coach ?? "MAPLE"), (e) => setError(said(e)));
  }, []);
  const choose = async (next: CoachChoice) => {
    const was = coach;
    setCoach(next);
    setError(null);
    try {
      await chooseCoach(next);
    } catch (e) {
      setCoach(was);
      setError(said(e));
    }
  };
  return (
    <>
      <section className="card space-y-4 p-5">
        <div>
          <h3 className="font-semibold text-heading">Your Coach</h3>
          <p className="mt-1 text-sm text-muted">Only for you. Routes and photos never go to any coach.</p>
        </div>
        <fieldset className="space-y-2" disabled={coach === null}>
          <SectionHeader>Who coaches you</SectionHeader>
          {CHOICES.map((c) => (
            <label key={c.id} className="flex items-start gap-2 text-sm">
              <input type="radio" name="coach" className="mt-1" checked={coach === c.id} onChange={() => void choose(c.id)} />
              <span>
                <span className="font-medium text-heading">{c.label}</span>
                <span className="block text-muted">{c.detail}</span>
              </span>
            </label>
          ))}
        </fieldset>
        {error ? (
          <p className="text-sm text-error" role="alert">
            {error}
          </p>
        ) : null}
      </section>
      {coach === "MAPLE" ? <AiSettingsPanel /> : null}
      {coach === null ? null : <AgentKeysSection chosen={coach === "AGENT"} />}
    </>
  );
}

/** Making a key belongs to having an agent as the coach. A key that still works is listed whatever is chosen. */
function AgentKeysSection({ chosen }: { chosen: boolean }) {
  const { household } = useHousehold();
  const [keys, setKeys] = useState<Agent[]>([]);
  const [name, setName] = useState("");
  const [privateRecords, setPrivateRecords] = useState(false);
  const [heartRate, setHeart] = useState(false);
  const [made, setMade] = useState<string | null>(null);
  const [removing, setRemoving] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const load = useCallback(async () => setKeys(await agents()), []);
  useEffect(() => {
    load().catch((e) => setError(said(e)));
  }, [load]);
  const act = async (work: () => Promise<unknown>) => {
    setError(null);
    try {
      await work();
    } catch (e) {
      setError(said(e));
    }
    await load().catch((e) => setError(said(e)));
  };

  if (!chosen && keys.length === 0 && !error) return null;
  return (
    <section className="card space-y-4 p-5">
      <div>
        <h3 className="font-semibold text-heading">Agent Keys</h3>
        <p className="mt-1 text-sm text-muted">
          {chosen
            ? "A key lets an AI agent read your records and propose reviews, workouts and changes. Nothing it proposes counts until you approve it. It never sees routes or photos."
            : `${keys.length === 1 ? "This key still works" : "These keys still work"}, whoever coaches you. Remove any you no longer use.`}
        </p>
      </div>
      {keys.length ? (
        <ul className="divide-y divide-[var(--erv-outline-variant)] rounded-card border border-[var(--erv-outline-variant)] text-sm">
          {keys.map((k) => (
            <li key={k.id} className="flex flex-wrap items-center justify-between gap-3 px-4 py-3">
              <span className="min-w-0">
                <span className="block break-words text-heading">{k.label}</span>
                <span className="block text-xs text-muted">
                  {k.private_records ? "Sees your private records" : "Sees only what is shared"} · {k.last_used_utc ? `Last used ${day(k.last_used_utc)}` : `Made ${day(k.created_utc)}, not used yet`}
                </span>
              </span>
              <span className="flex items-center gap-3">
                <label className="flex items-center gap-2 text-sm">
                  <input type="checkbox" aria-label={`Heart rate for ${k.label}`} checked={k.heart_rate} onChange={(e) => void act(() => setHeartRate(k.id, e.target.checked))} />
                  Heart rate
                </label>
                <button
                  type="button"
                  className="btn-ghost px-3 py-1 text-xs"
                  aria-label={removing === k.id ? `Confirm removing ${k.label}` : `Remove ${k.label}`}
                  onClick={() => {
                    if (removing !== k.id) return setRemoving(k.id);
                    setRemoving(null);
                    void act(() => removeAgent(k.id));
                  }}
                >
                  {removing === k.id ? "Really remove?" : "Remove"}
                </button>
              </span>
            </li>
          ))}
        </ul>
      ) : null}
      {error ? (
        <p className="text-sm text-error" role="alert">
          {error}
        </p>
      ) : null}
      {chosen ? <ActionForm
        label="Make a key"
        busyLabel="Making…"
        disabled={!name.trim()}
        run={async () => {
          setMade(null);
          setMade(await makeAgent(household.slug, { name, privateRecords, heartRate }));
          setName("");
          setPrivateRecords(false);
          setHeart(false);
          await load();
        }}
      >
        <Field id="agent-name" label="Name" hint="Shown beside what the agent proposes.">
          <input id="agent-name" className="input" value={name} onChange={(e) => setName(e.target.value)} placeholder="Coach on the desktop" autoComplete="off" />
        </Field>
        <Allow checked={privateRecords} set={setPrivateRecords} label="My private records" hint="A coach needs this. Without it the agent sees only what is shared with the household, so none of your body, goal or profile records." />
        <Allow checked={heartRate} set={setHeart} label="My heart rate" hint="Averages, zones and full recordings of your workouts. The maximum and resting heart rate in your training profile come with your private records either way." />
        {made ? (
          <div className="space-y-2 rounded-card border border-[var(--erv-outline-variant)] p-3 text-sm" role="status">
            <p>Copy the key now. It won&apos;t be shown again, and whoever has it can read what you allowed.</p>
            <p className="select-all break-all font-mono text-xs">{made}</p>
            <CopyKey text={made} />
            <p>The agent connects to this address over MCP, with the key as its bearer token:</p>
            <p className="select-all break-all font-mono text-xs">{`${window.location.origin}/mcp`}</p>
            <p>
              Ask it to read <code className="font-mono text-xs">coach_guide</code> for training reviews,{" "}
              <code className="font-mono text-xs">workout_guide</code> to add or edit workouts (using{" "}
              <code className="font-mono text-xs">training_context</code>,{" "}
              <code className="font-mono text-xs">list_catalog</code>, and{" "}
              <code className="font-mono text-xs">check_workout</code>), or{" "}
              <code className="font-mono text-xs">program_guide</code> to build full weekly plans (with{" "}
              <code className="font-mono text-xs">check_program</code> and{" "}
              <code className="font-mono text-xs">list_requests</code>).
            </p>
          </div>
        ) : null}
      </ActionForm> : null}
    </section>
  );
}

function CopyKey({ text }: { text: string }) {
  const [copied, setCopied] = useState<boolean | null>(null);
  const copy = () =>
    void Promise.resolve()
      .then(() => navigator.clipboard.writeText(text))
      .then(() => setCopied(true), () => setCopied(false));
  return (
    <button type="button" className="btn-ghost py-1 text-xs" onClick={copy}>
      {copied === null ? "Copy key" : copied ? "Copied" : "Select it to copy"}
    </button>
  );
}

function Allow({ checked, set, label, hint }: { checked: boolean; set: (v: boolean) => void; label: string; hint: string }) {
  return (
    <label className="flex items-start gap-2 text-sm">
      <input type="checkbox" className="mt-1" checked={checked} onChange={(e) => set(e.target.checked)} />
      <span>
        <span className="font-medium text-heading">
          <FieldLabel>{label}</FieldLabel>
        </span>
        <span className="block text-muted">{hint}</span>
      </span>
    </label>
  );
}
