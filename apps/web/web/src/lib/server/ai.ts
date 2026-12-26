/** The coach's settings on ERV's own server (SCHEMA §11.2). Asking it goes through `lib/aiClient.ts`. */
import type { AiModelsResult, AiSettings, AiSettingsUpdate, AiTestRequest, AiTestResult } from "../api";
import { send } from "./http";

export const ai = {
  getAiSettings: () => send<AiSettings>("/ai/settings"),
  updateAiSettings: (json: AiSettingsUpdate) => send<AiSettings>("/ai/settings", { method: "PUT", json }),
  testAiConnection: (json: AiTestRequest) => send<AiTestResult>("/ai/test", { json }),
  aiModels: () => send<AiModelsResult>("/ai/models"),
};
