import { appendFileSync } from "node:fs";
import { commentOnPullRequest } from "./comment.js";
import { readLatestRun, renderSummary, annotationCommands } from "./reader.js";

const input = (name, fallback) =>
  process.env[`INPUT_${name.toUpperCase()}`] ??
  process.env[`INPUT_${name.toUpperCase().replaceAll("-", "_")}`] ?? fallback;
const result = readLatestRun(
  input("report-directory", ".gradle/build-diagnostics"),
  input("run-id", ""),
);

let summary = renderSummary(result, input("max-diagnostics", "20"));
const outcome = input("build-outcome", "");
const step = ["success", "failure", "cancelled", "skipped"].includes(outcome) ? outcome : "";
if (step) {
  summary += `\nGradle step: **${step}**.\n`;
  if (result.outcome && result.outcome !== step)
    summary += "\n**The step and report disagree. Check the selected run.**\n";
}
writeSummary(summary);
writeOutputs(result);

const policy = input("pr-comment", "disabled");
if (policy !== "disabled") {
  try {
    await commentOnPullRequest(result, {
      policy,
      step,
      token: input("github-token", ""),
      id: input("comment-id", "default"),
      detail: input("comment-detail", "counts"),
      limit: input("max-diagnostics", "20"),
    });
  } catch {
    process.stdout.write("::warning::Could not update the diagnostics PR comment. Check token permissions.\n");
  }
}

if ((!step || !result.outcome || step === result.outcome) && input("annotations", "false").toLowerCase() === "true") {
  annotationCommands(
    result,
    process.env.GITHUB_WORKSPACE ?? process.cwd(),
    input("max-annotations", "10"),
  )
    .filter(Boolean)
    .forEach((command) => process.stdout.write(`${command}\n`));
}

function writeSummary(summary) {
  if (process.env.GITHUB_STEP_SUMMARY)
    appendFileSync(process.env.GITHUB_STEP_SUMMARY, summary);
  else process.stdout.write(summary);
}

function writeOutputs(report) {
  if (!process.env.GITHUB_OUTPUT) return;
  const errors =
    report.diagnostics?.filter((diagnostic) => diagnostic.severity === "error")
      .length ?? 0;
  const warnings =
    report.diagnostics?.filter(
      (diagnostic) => diagnostic.severity === "warning",
    ).length ?? 0;
  appendFileSync(
    process.env.GITHUB_OUTPUT,
    `state=${report.state}\nrun-id=${report.runId ?? ""}\n` +
    `outcome=${report.outcome ?? ""}\nrun-directory=${report.runDirectory ?? ""}\nerror-count=${errors}\nwarning-count=${warnings}\n`,
  );
}
