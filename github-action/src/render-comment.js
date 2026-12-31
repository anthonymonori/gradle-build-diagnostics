import { isSafeRelativePath, positiveInteger } from "./reader.js";

// Keep captured output literal, including HTML, mentions and table separators.
function literal(value) {
  return Array.from(String(value).slice(0, 500), (c) =>
    /[a-zA-Z0-9 ]/.test(c) ? c : /\s/.test(c) ? " " : `&#${c.codePointAt(0)};`,
  ).join("");
}

function source(diagnostic, repo, sha) {
  const { path, line } = diagnostic.location ?? {};
  if (!path) return "—";
  const label = literal(line ? `${path}:${line}` : path);
  if (!line || !isSafeRelativePath(path) || path.includes("\\")) return label;
  const url = path.split("/").map(encodeURIComponent).join("/")
    .replaceAll("(", "%28").replaceAll(")", "%29");
  return `[${label}](${repo}/blob/${sha}/${url}#L${line})`;
}

export function renderComment(report, { step, detail, limit, id }, env, sha) {
  const repo = `${env.GITHUB_SERVER_URL}/${env.GITHUB_REPOSITORY}`;
  const title = id === "default" ? "" : ` · ${literal(id)}`;
  const mismatch = step && report.outcome && step !== report.outcome;
  const status = mismatch ? "⚠️ Step and report disagree"
    : report.outcome === "failure" ? "❌ Build failed"
    : report.outcome === "success" ? "✅ Build successful"
    : report.state === "incomplete" ? "⚠️ Incomplete report"
    : "⚠️ Diagnostics unavailable";
  const lines = [`### Gradle Build Diagnostics${title}`, "", `**${status}**`];
  if (step && step !== report.outcome)
    lines.push("", `Gradle step: ${literal(step)} · Report: ${report.outcome ?? "unknown"}`);

  if (report.diagnostics && !mismatch) {
    const errors = report.diagnostics.filter((d) => d.severity === "error").length;
    const warnings = report.diagnostics.length - errors;
    lines.push("", `${errors} error${errors === 1 ? "" : "s"} · ${warnings} warning${warnings === 1 ? "" : "s"}`);
    if (detail !== "counts" && report.diagnostics.length)
      lines.push(...diagnosticTable(report.diagnostics, detail, limit, repo, sha));
  }
  lines.push("", `[View workflow run](${repo}/actions/runs/${env.GITHUB_RUN_ID}) · [Commit ${sha.slice(0, 7)}](${repo}/commit/${sha})`);
  return lines.join("\n");
}

function diagnosticTable(diagnostics, detail, limit, repo, sha) {
  const rows = [];
  const details = [];
  let remaining = 50000;
  for (const d of diagnostics.slice(0, positiveInteger(limit, 20))) {
    const icon = d.severity === "error" ? "🔴" : "🟡";
    const row = `| ${icon} | ${literal(d.taskPath ?? "—")} | ${source(d, repo, sha)} | ${literal(d.message)} |`;
    const context = detail === "context" && d.context.length
      ? `<details><summary>Diagnostic ${rows.length + 1}</summary>\n\n<pre>${d.context.slice(0, 8).map(literal).join("\n")}</pre>\n</details>`
      : "";
    // Leave space for the heading, footer and hidden comment identifiers.
    if (Buffer.byteLength(row + context) + 4 > remaining) break;
    remaining -= Buffer.byteLength(row + context) + 4;
    rows.push(row);
    if (context) details.push(context);
  }
  const lines = rows.length ? ["", "| | Task | Location | Message |", "|---|---|---|---|", ...rows] : [];
  if (rows.length < diagnostics.length)
    lines.push("", `Showing ${rows.length} of ${diagnostics.length} diagnostics.`);
  return [...lines, "", ...details];
}
