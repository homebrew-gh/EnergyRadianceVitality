import { StrictMode } from "react";
import { createRoot } from "react-dom/client";
import { BrowserRouter } from "react-router-dom";
import "./index.css";
import { SERVER } from "./lib/backend";
import { startTheme } from "./lib/theme";

if (SERVER) startTheme();

const { App } = await (import.meta.env.VITE_BACKEND === "server" ? import("./server/ServerApp") : import("./App"));

createRoot(document.getElementById("root")!).render(
  <StrictMode>
    <BrowserRouter>
      <App />
    </BrowserRouter>
  </StrictMode>,
);
