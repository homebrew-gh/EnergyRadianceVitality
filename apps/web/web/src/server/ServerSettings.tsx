/** Settings on ERV's own server. */
import { useCallback, useEffect, useState } from "react";
import { useNavigate } from "react-router-dom";
import { FieldLabel, SectionHeader } from "../components/FieldLabel";
import { PageHeader } from "../components/PageHeader";
import { SecretInput } from "../components/SecretInput";
import { theApp } from "../lib/server/app";
import { reopenGettingStarted } from "../lib/server/gettingStarted";
import * as session from "../lib/server/session";
import type { Invitation } from "../lib/server/session";
import { setTheme, useTheme } from "../lib/theme";
import { useWeightLoadUnit } from "../lib/weightLoadUnit";
import { CoachSection } from "./CoachSection";
import { ActionForm, Field } from "./forms";
import { ImportSection } from "./ImportSection";
import { NostrKeysSection } from "./NostrKeysSection";
import { useHousehold, useSession } from "./SessionContext";

const MIN_PASSWORD = 8;

export default function ServerSettings() {
  const { me, household } = useHousehold();
  const { signOut } = useSession();
  const navigate = useNavigate();
  const [unit, setUnit] = useWeightLoadUnit();
  const { theme } = useTheme();
  const [setupError, setSetupError] = useState<string | null>(null);
  return (
    <div className="w-full max-w-4xl space-y-6">
      <PageHeader title="Settings" description="Your account, the people here, units, the coach and your data." />
      <section className="card space-y-4 p-5">
        <div className="flex flex-wrap items-center justify-between gap-3">
          <div>
            <h3 className="font-semibold text-heading">Account</h3>
            <p className="text-sm text-muted">
              Signed in as {me.display_name} ({me.username})
            </p>
          </div>
          <div className="flex flex-wrap gap-2">
            <button
              type="button"
              className="btn-ghost text-sm"
              onClick={() => {
                setSetupError(null);
                reopenGettingStarted(theApp().store)
                  .then(() => navigate("/app/workouts"))
                  .catch((e: unknown) => setSetupError(e instanceof Error ? e.message : String(e)));
              }}
            >
              Show getting started
            </button>
            <button type="button" className="btn-ghost" onClick={() => void signOut()}>
              Sign out
            </button>
          </div>
        </div>
        {setupError ? (
          <p className="text-sm text-error" role="alert">
            {setupError}
          </p>
        ) : null}
        <ChangePasswordSection />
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

function ChangePasswordSection() {
  const { me } = useHousehold();
  const { refresh } = useSession();
  const [open, setOpen] = useState(false);
  const [currentPassword, setCurrentPassword] = useState("");
  const [newPassword, setNewPassword] = useState("");
  const [confirmPassword, setConfirmPassword] = useState("");
  const [saved, setSaved] = useState(false);

  if (!me.has_password) {
    return (
      <p className="border-t border-[var(--erv-outline-variant)] pt-3 text-sm text-muted">
        To set a password, stop ERV on your server, run Reset an Account, start it again and open the link it gives you.
      </p>
    );
  }

  if (!open) {
    return (
      <div className="border-t border-[var(--erv-outline-variant)] pt-3">
        <button
          type="button"
          className="btn-ghost text-sm"
          onClick={() => {
            setOpen(true);
            setSaved(false);
          }}
        >
          Change password
        </button>
        {saved ? (
          <p className="mt-2 text-sm text-heading" role="status">
            Password updated. Save it in your password manager in an entry named ERV.
          </p>
        ) : null}
      </div>
    );
  }

  const mismatch = confirmPassword.length > 0 && confirmPassword !== newPassword;
  const ready = currentPassword.length > 0 && newPassword.length >= MIN_PASSWORD && confirmPassword === newPassword;

  return (
    <div className="space-y-3 border-t border-[var(--erv-outline-variant)] pt-4">
      <SectionHeader>Change password</SectionHeader>
      <p className="text-sm text-muted">
        This signs out your other devices and stops your agent keys and links to other apps. You will need to make those again.
      </p>
      <ActionForm
        label="Save password"
        busyLabel="Saving…"
        disabled={!ready}
        run={async () => {
          await session.changePassword(currentPassword, newPassword);
          setCurrentPassword("");
          setNewPassword("");
          setConfirmPassword("");
          setSaved(true);
          setOpen(false);
          await refresh();
        }}
      >
        <input type="text" name="username" value={me.username} autoComplete="username" readOnly className="sr-only" tabIndex={-1} aria-hidden />
        <Field id="current-password" label="Current password">
          <SecretInput
            id="current-password"
            name="current-password"
            value={currentPassword}
            onChange={(e) => setCurrentPassword(e.target.value)}
            autoComplete="current-password"
          />
        </Field>
        <Field id="settings-new-password" label="New password" hint={`At least ${MIN_PASSWORD} characters`}>
          <SecretInput
            id="settings-new-password"
            name="new-password"
            value={newPassword}
            onChange={(e) => setNewPassword(e.target.value)}
            autoComplete="new-password"
          />
        </Field>
        <Field id="confirm-new-password" label="Confirm new password">
          <SecretInput
            id="confirm-new-password"
            name="confirm-new-password"
            value={confirmPassword}
            onChange={(e) => setConfirmPassword(e.target.value)}
            autoComplete="new-password"
          />
        </Field>
        {mismatch ? (
          <p className="text-sm text-error" role="alert">
            The new passwords do not match.
          </p>
        ) : null}
      </ActionForm>
      <button
        type="button"
        className="btn-ghost w-full"
        onClick={() => {
          setCurrentPassword("");
          setNewPassword("");
          setConfirmPassword("");
          setOpen(false);
        }}
      >
        Cancel
      </button>
    </div>
  );
}
