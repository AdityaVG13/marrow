import { StrictMode } from "react";
import { createRoot, hydrateRoot } from "react-dom/client";
import "./styles/tokens.css";
import "./styles/global.css";
import "./styles/pages.css";
import { App } from "./App";

const rootEl = document.getElementById("root")!;
const tree = (
  <StrictMode>
    <App />
  </StrictMode>
);

if (rootEl.hasChildNodes() && rootEl.innerHTML.trim() !== "<!--app-html-->") {
  hydrateRoot(rootEl, tree);
} else {
  createRoot(rootEl).render(tree);
}