import { useEffect, useState } from "react";
import { api, type AiSettings, type CoachChoice } from "../lib/api";
import { SERVER } from "../lib/backend";
import { onCoachChosen } from "../lib/server/agents";

export type CoachModeState = {
  ready: boolean;
  coach: CoachChoice;
  mapleEnabled: boolean;
  settings: AiSettings | null;
  models: string[];
};

const INITIAL: CoachModeState = {
  ready: false,
  coach: SERVER ? "MAPLE" : "OFF",
  mapleEnabled: false,
  settings: null,
  models: [],
};

export function useCoachMode(): CoachModeState {
  const [state, setState] = useState<CoachModeState>(INITIAL);

  useEffect(() => {
    let cancelled = false;
    const load = () => {
      void api
        .getAiSettings()
        .then((settings) => {
          if (cancelled) return;
          const coach: CoachChoice = settings.coach ?? (settings.enabled ? "MAPLE" : "OFF");
          const mapleEnabled = Boolean(settings.enabled && coach === "MAPLE");
          setState({ ready: true, coach, mapleEnabled, settings, models: [] });
          if (mapleEnabled) {
            void api
              .aiModels()
              .then((res) => {
                if (!cancelled) {
                  setState((prev) => ({ ...prev, models: res.models ?? [] }));
                }
              })
              .catch(() => undefined);
          }
        })
        .catch(() => {
          if (!cancelled) {
            setState({ ready: true, coach: "OFF", mapleEnabled: false, settings: null, models: [] });
          }
        });
    };
    load();
    const stop = SERVER ? onCoachChosen(load) : () => undefined;
    return () => {
      cancelled = true;
      stop();
    };
  }, []);

  return state;
}
