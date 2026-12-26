import { Navigate, Route, Routes } from "react-router-dom";
import { AuthProvider, useAuth } from "./lib/auth";
import { SessionWatcher } from "./lib/sessionWatcher";
import { hasRelayConfigured } from "./lib/relayUrl";
import { appRoutes } from "./routes/appRoutes";
import { AppShell } from "./routes/AppShell";
import { MediaGalleryTab } from "./routes/MediaGalleryTab";
import { SettingsTab } from "./routes/SettingsTab";
import { ErvLogo } from "./components/ErvLogo";
import { SetupRoute } from "./routes/SetupRoute";
import { UnlockRoute } from "./routes/UnlockRoute";

export function App() {
  return (
    <AuthProvider>
      <Gate />
    </AuthProvider>
  );
}

function Gate() {
  const { status, loading } = useAuth();

  if (loading) {
    return (
      <div className="h-full flex flex-col items-center justify-center gap-3 text-muted">
        <ErvLogo variant="onLight" size="lg" showWordmark />
        <span className="text-sm">Loading…</span>
      </div>
    );
  }

  return (
    <>
      <SessionWatcher />
      <Routes>
      <Route path="/setup" element={<SetupRoute />} />
      <Route path="/unlock" element={<UnlockRoute />} />
      {appRoutes(<AppShell />, <MediaGalleryTab />, <SettingsTab />)}
      <Route path="*" element={<RootRedirect status={status} />} />
    </Routes>
    </>
  );
}

function RootRedirect({
  status,
}: {
  status: ReturnType<typeof useAuth>["status"];
}) {
  if (!status?.has_state) return <Navigate to="/setup" replace />;
  if (!status.unlocked) return <Navigate to="/unlock" replace />;
  if (!hasRelayConfigured(status)) return <Navigate to="/setup" replace />;
  return <Navigate to="/app" replace />;
}
