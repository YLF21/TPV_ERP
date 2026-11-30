import { createRoot } from "react-dom/client";
import { MigrationApp } from "./MigrationApp";
import "./migration.css";
import "./workspace.css";

createRoot(document.getElementById("root")!).render(<MigrationApp />);
