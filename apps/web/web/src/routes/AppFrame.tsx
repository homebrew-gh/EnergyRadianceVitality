import { useEffect, useState, type ReactNode } from "react";
import { NavLink, Outlet, useLocation } from "react-router-dom";
import clsx from "clsx";
import { CatalogEditorProvider } from "../lib/catalogEditorData";
import { EquipmentProvider } from "../lib/equipmentData";
import { TrainingHistoryProvider } from "../lib/trainingHistoryData";
import { TrainingProfileProvider } from "../lib/trainingProfileData";
import { TrainingProvider } from "../lib/trainingData";
import { ErvLogo, ErvSunMark } from "../components/ErvLogo";
import { NavIcon, type NavIconName } from "../components/NavIcon";
import { WeeklyCoachProvider } from "../lib/coachWeeklyData";
import { WeeklyCoachStatus } from "../components/WeeklyCoachStatus";

export type NavItem = { to: string; label: string; icon: NavIconName; badge?: number };
export type NavGroup = { title: string; items: NavItem[] };

/** The sidebar, in the order the PC Workout Builder Review's navigation plan lays out. */
export const NAV_GROUPS: NavGroup[] = [
  {
    title: "Train",
    items: [
      { to: "/app/workouts", label: "Workouts", icon: "workouts" },
      { to: "/app/planner", label: "Planner", icon: "planner" },
      { to: "/app/progress", label: "Progress", icon: "progress" },
    ],
  },
  {
    title: "Library",
    items: [
      { to: "/app/routines", label: "Routines", icon: "routines" },
      { to: "/app/exercises", label: "Exercises", icon: "exercises" },
      { to: "/app/equipment", label: "Equipment", icon: "equipment" },
      { to: "/app/media", label: "Media", icon: "media" },
    ],
  },
  {
    title: "You",
    items: [
      { to: "/app/profile", label: "Training Profile", icon: "profile" },
      { to: "/app/settings", label: "Settings", icon: "settings" },
    ],
  },
];

const COLLAPSED_KEY = "erv.sidebarCollapsed";

function readCollapsed(): boolean {
  try {
    return window.localStorage.getItem(COLLAPSED_KEY) === "1";
  } catch {
    return false;
  }
}

function writeCollapsed(collapsed: boolean) {
  try {
    window.localStorage.setItem(COLLAPSED_KEY, collapsed ? "1" : "0");
  } catch {
    // Private windows can refuse storage; the sidebar just opens expanded next time.
  }
}

export function sidebarLinkClass(collapsed: boolean) {
  return ({ isActive }: { isActive: boolean }) =>
    clsx(
      "relative flex items-center gap-3 rounded-xl py-2 text-sm transition",
      collapsed ? "justify-center px-2" : "px-3",
      isActive
        ? "bg-white/20 font-semibold text-white shadow-sm"
        : "text-white/82 hover:bg-white/10 hover:text-white",
    );
}

function Sidebar({
  groups,
  footer,
  collapsed,
  onToggleCollapsed,
  onClose,
}: {
  groups: NavGroup[];
  footer: (collapsed: boolean) => ReactNode;
  collapsed: boolean;
  /** Absent in the phone-width drawer, which closes instead of folding. */
  onToggleCollapsed?: () => void;
  onClose?: () => void;
}) {
  const linkClass = sidebarLinkClass(collapsed);

  return (
    <div className="app-header flex h-full flex-col gap-4 overflow-y-auto px-3 py-4">
      <div className={clsx("flex items-center gap-2", collapsed ? "justify-center" : "justify-between px-1")}>
        {collapsed ? <ErvSunMark size={30} /> : <ErvLogo variant="onDark" size="sm" />}
        {onClose ? (
          <button
            type="button"
            className="rounded-lg p-1.5 text-white/82 hover:bg-white/10 hover:text-white"
            onClick={onClose}
            aria-label="Close menu"
          >
            <NavIcon name="close" />
          </button>
        ) : null}
      </div>

      <nav className="flex flex-1 flex-col gap-4" aria-label="Main">
        {groups.map((group) => (
          <div key={group.title} className="space-y-1">
            {collapsed ? (
              <div className="mx-2 border-t border-white/20" aria-hidden />
            ) : (
              <div className="px-3 text-xs font-semibold text-white/60">{group.title}</div>
            )}
            {group.items.map((item) => (
              <NavLink
                key={item.to}
                to={item.to}
                className={linkClass}
                title={collapsed ? item.label : undefined}
                aria-label={collapsed ? item.label : undefined}
              >
                <NavIcon name={item.icon} className="shrink-0" />
                {collapsed ? (
                  item.badge && item.badge > 0 ? (
                    <span
                      className="absolute right-1.5 top-1.5 h-2 w-2 rounded-full bg-amber-300"
                      aria-label={`${item.badge} pending`}
                    />
                  ) : null
                ) : (
                  <>
                    <span className="truncate">{item.label}</span>
                    {item.badge && item.badge > 0 ? (
                      <span
                        className="ml-auto rounded-full bg-white/25 px-2 py-0.5 text-[11px] font-semibold leading-none text-white tabular-nums"
                        aria-label={`${item.badge} pending`}
                      >
                        {item.badge}
                      </span>
                    ) : null}
                  </>
                )}
              </NavLink>
            ))}
          </div>
        ))}
      </nav>

      <div className="space-y-1 border-t border-white/20 pt-3">
        {footer(collapsed)}
        {onToggleCollapsed ? (
          <button
            type="button"
            className={clsx(linkClass({ isActive: false }), "w-full")}
            onClick={onToggleCollapsed}
            title={collapsed ? "Expand sidebar" : undefined}
            aria-label={collapsed ? "Expand sidebar" : "Collapse sidebar"}
          >
            <NavIcon name={collapsed ? "expand" : "collapse"} className="shrink-0" />
            {collapsed ? null : <span>Collapse</span>}
          </button>
        ) : null}
      </div>
    </div>
  );
}

/** The app around every page: the sidebar, and the data the pages share. */
export function AppFrame({
  groups = NAV_GROUPS,
  footer,
  banner = null,
  around = (children) => children,
}: {
  groups?: NavGroup[];
  /** What stands under the links, such as the way out. */
  footer: (collapsed: boolean) => ReactNode;
  banner?: ReactNode;
  /** Providers that need the shared data. */
  around?: (children: ReactNode) => ReactNode;
}) {
  const location = useLocation();
  const [collapsed, setCollapsed] = useState(readCollapsed);
  const [drawerOpen, setDrawerOpen] = useState(false);

  useEffect(() => {
    setDrawerOpen(false);
  }, [location.pathname]);

  const toggleCollapsed = () => {
    setCollapsed((was) => {
      writeCollapsed(!was);
      return !was;
    });
  };

  return (
    <TrainingProvider>
      <CatalogEditorProvider>
        <EquipmentProvider>
          <TrainingProfileProvider>
            <TrainingHistoryProvider>
              {around(
              <WeeklyCoachProvider>
              <div className="flex min-h-full">
                <aside
                  className={clsx(
                    "sticky top-0 hidden h-screen shrink-0 md:block",
                    collapsed ? "w-[4.5rem]" : "w-56",
                  )}
                >
                  <Sidebar groups={groups} footer={footer} collapsed={collapsed} onToggleCollapsed={toggleCollapsed} />
                </aside>

                {drawerOpen ? (
                  <div className="fixed inset-0 z-40 md:hidden">
                    <button
                      type="button"
                      className="absolute inset-0 bg-black/40"
                      aria-label="Close menu"
                      onClick={() => setDrawerOpen(false)}
                    />
                    <aside className="relative h-full w-64 shadow-xl">
                      <Sidebar groups={groups} footer={footer} collapsed={false} onClose={() => setDrawerOpen(false)} />
                    </aside>
                  </div>
                ) : null}

                <div className="flex min-w-0 flex-1 flex-col">
                  <header className="app-header flex items-center gap-3 px-4 py-2 shadow-md md:hidden">
                    <button
                      type="button"
                      className="rounded-lg p-1.5 text-white hover:bg-white/10"
                      onClick={() => setDrawerOpen(true)}
                      aria-label="Open menu"
                    >
                      <NavIcon name="menu" />
                    </button>
                    <ErvLogo variant="onDark" size="sm" />
                  </header>
                  {banner}
                  <main className="w-full flex-1 px-4 py-5 md:px-6">
                    <Outlet />
                  </main>
                </div>
              </div>
              <WeeklyCoachStatus />
              </WeeklyCoachProvider>
              )}
            </TrainingHistoryProvider>
          </TrainingProfileProvider>
        </EquipmentProvider>
      </CatalogEditorProvider>
    </TrainingProvider>
  );
}
