/** The app on ERV's own server: sign-in, then the pages. */
import { setTheme, useTheme } from "../lib/theme";
import { lazy, Suspense, useCallback, useEffect, useMemo, useState } from "react";
import { Navigate, Route, Routes, useLocation } from "react-router-dom";
import clsx from "clsx";
import { AuthCard } from "../components/AuthCard";
import { NavIcon } from "../components/NavIcon";
import { usePendingApprovals } from "../hooks/usePendingApprovals";
import { closeApp, openApp } from "../lib/server/app";
import { refreshPendingApprovals } from "../lib/server/approvals";
import { AppFrame, NAV_GROUPS, sidebarLinkClass } from "../routes/AppFrame";
import { appRoutes } from "../routes/appRoutes";
import { ApprovalsPage } from "./ApprovalsPage";
import { RecordingsPage } from "./RecordingsPage";
import { SessionProvider, useHousehold, useSession } from "./SessionContext";
import { FirstHousehold, Join, ResetPassword, SignIn } from "./SignIn";

const ServerSettings = lazy(() => import("./ServerSettings"));

const GROUPS = NAV_GROUPS.map((g) => (g.title === "Train" ? { ...g, items: [...g.items, { to: "/app/approvals", label: "Approvals", icon: "approvals" as const }] } : g));

export function App() {
  return (
    <SessionProvider>
      <Gate />
    </SessionProvider>
  );
}

function Gate() {
  const { state, refresh } = useSession();
  const { pathname } = useLocation();

  // Browsers drop the sign-in cookie here, so signing in would only lead back to signing in.
  if (!window.isSecureContext) return <NeedsHttps />;
  // These links work whether or not someone is signed in on this browser.
  if (pathname === "/reset-password") return <ResetPassword />;
  if (state.status === "loading") return <Loading />;
  if (state.status === "unreachable") return <Unreachable message={state.message} again={refresh} />;
  if (state.status !== "signed-in") return pathname === "/invite" ? <Join /> : <SignIn />;
  if (!state.household) return <FirstHousehold />;
  return <Household key={`${state.profile.id}:${state.household.slug}`} />;
}

const Loading = () => <p className="p-8 text-center text-muted">Loading…</p>;

function Unreachable({ message, again }: { message: string; again: () => Promise<void> }) {
  return (
    <AuthCard title="Can't reach the server" subtitle={message}>
      <button type="button" className="btn-primary w-full" onClick={() => void again()}>
        Try again
      </button>
    </AuthCard>
  );
}

/** Everything of the open household, once its records are here. */
function Household() {
  const { me, household } = useHousehold();
  const pending = usePendingApprovals();
  const [state, setState] = useState<{ ready?: true; error?: string }>({});
  const load = useCallback(async () => {
    setState({});
    try {
      await openApp(household.slug, me.id);
      void refreshPendingApprovals();
      setState({ ready: true });
    } catch (e) {
      setState({ error: e instanceof Error ? e.message : String(e) });
    }
  }, [household.slug, me.id]);
  useEffect(() => {
    void load();
    return closeApp;
  }, [load]);
  useEffect(() => {
    if (!state.ready) return;
    const onVisible = () => {
      if (document.visibilityState === "visible") void refreshPendingApprovals();
    };
    document.addEventListener("visibilitychange", onVisible);
    return () => document.removeEventListener("visibilitychange", onVisible);
  }, [state.ready]);
  const groups = useMemo(
    () =>
      GROUPS.map((g) => ({
        ...g,
        items: g.items.map((item) =>
          item.to === "/app/approvals" ? { ...item, badge: pending.total } : item,
        ),
      })),
    [pending.total],
  );

  if (state.error) return <Unreachable message={state.error} again={load} />;
  if (!state.ready) return <Loading />;
  return (
    <Routes>
      {appRoutes(
        <AppFrame groups={groups} footer={(collapsed) => (
            <>
              <ThemeSwitch collapsed={collapsed} />
              <SignOut collapsed={collapsed} />
            </>
          )} />,
        <RecordingsPage />,
        <Suspense fallback={<Loading />}>
          <ServerSettings />
        </Suspense>,
        <Route path="approvals" element={<ApprovalsPage />} />,
      )}
      <Route path="*" element={<Navigate to="/app" replace />} />
    </Routes>
  );
}

function ThemeSwitch({ collapsed }: { collapsed: boolean }) {
  const { dark } = useTheme();
  const label = dark ? "Light mode" : "Dark mode";
  return (
    <button
      type="button"
      className={clsx(sidebarLinkClass(collapsed)({ isActive: false }), "w-full")}
      onClick={() => setTheme(dark ? "light" : "dark")}
      title={collapsed ? label : undefined}
      aria-label={collapsed ? label : undefined}
    >
      <NavIcon name={dark ? "sun" : "moon"} className="shrink-0" />
      {collapsed ? null : <span>{label}</span>}
    </button>
  );
}

function SignOut({ collapsed }: { collapsed: boolean }) {
  const { signOut } = useSession();
  return (
    <button
      type="button"
      className={clsx(sidebarLinkClass(collapsed)({ isActive: false }), "w-full")}
      onClick={() => void signOut()}
      title={collapsed ? "Sign out" : undefined}
      aria-label={collapsed ? "Sign out" : undefined}
    >
      <NavIcon name="lock" className="shrink-0" />
      {collapsed ? null : <span>Sign out</span>}
    </button>
  );
}

function NeedsHttps() {
  return (
    <AuthCard title="Open ERV over https" subtitle="This address isn't encrypted, so ERV won't sign you in here.">
      <div className="space-y-3 text-sm">
        <p>In StartOS, open ERV&apos;s Web UI and use one of the addresses that start with https://.</p>
        <p>
          If your browser warns about the certificate, this device doesn&apos;t trust your server yet. Start9 explains how to{" "}
          <a className="text-primary underline" href="https://docs.start9.com/start-os/trust-ca.html" target="_blank" rel="noreferrer">
            trust its certificate
          </a>
          .
        </p>
      </div>
    </AuthCard>
  );
}
