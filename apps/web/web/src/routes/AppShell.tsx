import { useState } from "react";
import { useNavigate } from "react-router-dom";
import clsx from "clsx";
import { NavIcon } from "../components/NavIcon";
import { RelaySidebarStatus, RelayStatusBanner, RelayStatusProvider } from "../components/RelayStatus";
import { useAuth } from "../lib/auth";
import { passphraseIsSet } from "../lib/passphrase";
import { AppFrame, sidebarLinkClass } from "./AppFrame";

/** The relay companion's frame: relay status, and Lock when there is a passphrase. */
export function AppShell() {
  return (
    <AppFrame
      footer={(collapsed) => <Footer collapsed={collapsed} />}
      banner={<RelayStatusBanner />}
      around={(children) => <RelayStatusProvider>{children}</RelayStatusProvider>}
    />
  );
}

function Footer({ collapsed }: { collapsed: boolean }) {
  const { status, lock } = useAuth();
  const navigate = useNavigate();
  const [locking, setLocking] = useState(false);

  const onLock = async () => {
    if (locking) return;
    setLocking(true);
    try {
      await lock();
      navigate("/unlock", { replace: true });
    } finally {
      setLocking(false);
    }
  };

  return (
    <>
      <RelaySidebarStatus collapsed={collapsed} />
      {passphraseIsSet(status) ? (
        <button
          type="button"
          className={clsx(sidebarLinkClass(collapsed)({ isActive: false }), "w-full disabled:opacity-50")}
          onClick={() => void onLock()}
          disabled={locking}
          title={collapsed ? "Lock" : undefined}
          aria-label={collapsed ? "Lock" : undefined}
        >
          <NavIcon name="lock" className="shrink-0" />
          {collapsed ? null : <span>{locking ? "Locking…" : "Lock"}</span>}
        </button>
      ) : null}
    </>
  );
}
