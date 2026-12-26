/** Settings on ERV's own server. */
import { useCallback, useEffect, useState } from "react";
import { FieldLabel } from "../components/FieldLabel";
import { PageHeader } from "../components/PageHeader";
import * as session from "../lib/server/session";
import type { Invitation } from "../lib/server/session";
import { setTheme, useTheme } from "../lib/theme";
import { useWeightLoadUnit } from "../lib/weightLoadUnit";
import { CoachSection } from "./CoachSection";
import { ActionForm, Field } from "./forms";
import { ImportSection } from "./ImportSection";
import { NostrKeysSection } from "./NostrKeysSection";
import { useHousehold, useSession } from "./SessionContext";

export default function ServerSettings() {
  const { me, household } = useHousehold();
  const { signOut } = useSession();
  const [unit, setUnit] = useWeightLoadUnit();
  const { theme } = useTheme();
  return (
    <div className="w-full max-w-4xl space-y-6">
      <PageHeader title="Settings" description="Your account, the people here, units, the coach and your data." />
      <section className="card flex flex-wrap items-center justify-between gap-3 p-5">
        <div>
          <h3 className="font-semibold text-heading">Account</h3>
          <p className="text-sm text-muted">
            Signed in as {me.display_name} ({me.username})
          </p>
        </div>
        <button type="button" className="btn-ghost" onClick={() => void signOut()}>
          Sign out
        </button>
      </section>
      <HouseholdSection />
      <NostrKeysSection />
      <CoachSection />
      <section className="card space-y-3 p-5">
        <h3 className="font-semibold text-heading">Appearance</h3>
        <p className="text-sm text-muted">For this browser.</p>
        <div className="flex flex-wrap gap-2">
          {([["light", "Light"], ["dark", "Dark"], ["system", "Match this device"]] as const).map(([value, label]) => (
            <button key={value} type="button" className={theme === value ? "btn-primary" : "btn-ghost"} aria-pressed={theme === value} onClick={() => setTheme(value)}>
              {label}
            </button>
          ))}
        </div>
      </section>
      <section className="card space-y-3 p-5">
        <h3 className="font-semibold text-heading">Units</h3>
        <p className="text-sm text-muted">For loads in the builder and distances on routes, in this browser. Weights are always stored in kg.</p>
        <p className="label mb-2">
          <FieldLabel>Weight training loads</FieldLabel>
        </p>
        <div className="flex gap-2">
          <button type="button" className={unit === "KG" ? "btn-primary" : "btn-ghost"} aria-pressed={unit === "KG"} onClick={() => setUnit("KG")}>
            Kilograms
          </button>
          <button type="button" className={unit === "LB" ? "btn-primary" : "btn-ghost"} aria-pressed={unit === "LB"} onClick={() => setUnit("LB")}>
            Pounds
          </button>
        </div>
      </section>
      {household.role === "owner" ? <ImportSection /> : null}
      <section className="card p-5">
        <h3 className="font-semibold text-heading">Your Data</h3>
        <p className="mt-1 text-sm text-muted">
          Your records are kept on this server, and your phone keeps its own copy. Everything is private to you unless you share it. Body photos are never shown here, only on your phone.
        </p>
      </section>
    </div>
  );
}

function HouseholdSection() {
  const { me, household, members } = useHousehold();
  const { state, choose } = useSession();
  const owner = household.role === "owner";
  const households = state.status === "signed-in" ? state.households : [];
  const [open, setOpen] = useState<Invitation[]>([]);
  const [who, setWho] = useState("");
  const [made, setMade] = useState<{ link: string | null } | null>(null);
  const [error, setError] = useState<string | null>(null);

  const load = useCallback(async () => {
    if (owner) setOpen(await session.invitations());
  }, [owner]);
  useEffect(() => {
    load().catch((e: Error) => setError(e.message));
  }, [load]);

  return (
    <section className="card space-y-4 p-5">
      <div>
        <h3 className="font-semibold text-heading">People</h3>
        <p className="mt-1 text-sm text-muted">Who can open {household.title}.</p>
      </div>
      {households.length > 1 ? (
        <Field id="household" label="Household">
          <select id="household" className="input" value={household.slug} onChange={(e) => choose(e.target.value)}>
            {households.map((h) => (
              <option key={h.slug} value={h.slug}>
                {h.title}
              </option>
            ))}
          </select>
        </Field>
      ) : null}
      <ul className="divide-y divide-[var(--erv-outline-variant)] rounded-card border border-[var(--erv-outline-variant)] text-sm ">
        {members.map((m) => (
          <li key={m.user_id} className="flex justify-between gap-3 px-4 py-3">
            <span>
              {m.display_name}
              {m.user_id === me.id ? " (you)" : ""}
            </span>
            <span className="text-muted">{m.role}</span>
          </li>
        ))}
        {open.map((i) => (
          <li key={i.id} className="flex items-center justify-between gap-3 px-4 py-3">
            <span className="min-w-0 truncate text-muted">Invited: {i.email ?? i.nostr_pubkey}</span>
            <button
              type="button"
              className="btn-ghost shrink-0 px-3 py-1 text-xs"
              onClick={() => session.revokeInvitation(i.id).then(load).catch((e: Error) => setError(e.message))}
            >
              Take back
            </button>
          </li>
        ))}
      </ul>
      {error ? (
        <p className="text-sm text-error" role="alert">
          {error}
        </p>
      ) : null}
      {owner ? (
        <ActionForm
          label="Invite"
          busyLabel="Inviting…"
          disabled={!who.trim()}
          run={async () => {
            const w = who.trim();
            setMade(await session.invite(w.startsWith("npub1") ? { npub: w } : { email: w }));
            setWho("");
            await load();
          }}
        >
          <Field id="invite" label="Invite someone" hint="They get their own private records. They only see the workouts, plans and equipment you choose to share.">
            <input id="invite" className="input" value={who} onChange={(e) => setWho(e.target.value)} placeholder="Email address or npub1…" autoCapitalize="none" autoComplete="off" />
          </Field>
          {made ? (
            made.link ? (
              <div className="rounded-card border border-[var(--erv-outline-variant)] space-y-1 p-3 text-sm ">
                <p>Send them this link. It works once, for 7 days, and lets whoever has it join.</p>
                <p className="break-all font-mono text-xs">{made.link}</p>
              </div>
            ) : (
              <p className="rounded-card border border-[var(--erv-outline-variant)] p-3 text-sm ">They can join now by signing in here with that key.</p>
            )
          ) : null}
        </ActionForm>
      ) : null}
    </section>
  );
}
