import { readFileSync } from "node:fs";
import { createHash } from "node:crypto";
import { renderComment } from "./render-comment.js";

const warn = (message) => process.stdout.write(`::warning::${message}\n`);

export async function commentOnPullRequest(report, options, env = process.env, request = fetch) {
  if (env.GITHUB_EVENT_NAME !== "pull_request") return;
  const { pull_request: pr } = JSON.parse(readFileSync(env.GITHUB_EVENT_PATH, "utf8"));
  if (!pr || pr.head?.repo?.full_name !== env.GITHUB_REPOSITORY) return;

  const { token, policy, id, detail, step } = options;
  if (!["on-failure", "always"].includes(policy))
    return warn("Set pr-comment to disabled, on-failure or always.");
  if (!["counts", "messages", "context"].includes(detail))
    return warn("Set comment-detail to counts, messages or context.");
  if (!token) return warn("PR comments require github-token with pull-requests: write.");

  // Strip the changing PR ref so reruns find the same comment.
  const workflow = env.GITHUB_WORKFLOW_REF.split("@")[0];
  const key = createHash("sha256")
    .update(JSON.stringify([workflow, env.GITHUB_JOB, id]))
    .digest("hex");
  const marker = `<!-- gradle-build-diagnostics:${key} -->`;
  const base = `${env.GITHUB_API_URL}/repos/${env.GITHUB_REPOSITORY}`;
  async function api(path, method = "GET", body) {
    const response = await request(base + path, {
      method,
      headers: { Authorization: `Bearer ${token}`, "Content-Type": "application/json" },
      body,
      redirect: "error",
      signal: AbortSignal.timeout(10000),
    });
    if (!response.ok) throw new Error("GitHub comment request failed");
    return response.json();
  }

  const thread = `/issues/${pr.number}/comments`;
  const stamp = `<!-- run:${env.GITHUB_RUN_NUMBER}:${env.GITHUB_RUN_ATTEMPT} -->`;
  for (let page = 1; page <= 10; page++) {
    const comments = await api(`${thread}?per_page=100&page=${page}`);
    const previous = comments.find(
      (comment) => comment.user?.login === "github-actions[bot]" &&
        comment.body?.startsWith(marker + "\n"),
    );
    if (!previous && comments.length === 100) continue;

    const failed = step === "failure" || (!step && report.outcome === "failure");
    if (!previous && policy === "on-failure" && !failed) return;

    // Older runs and attempts may finish after their replacement.
    const prior = previous?.body.split("\n")[1]?.match(/^<!-- run:(\d+):(\d+) -->$/);
    if (prior && (+prior[1] > +env.GITHUB_RUN_NUMBER ||
        (+prior[1] === +env.GITHUB_RUN_NUMBER && +prior[2] > +env.GITHUB_RUN_ATTEMPT))) return;

    const current = await api(`/pulls/${pr.number}`);
    if (current.state !== "open" || current.head.sha !== pr.head.sha) return;

    const text = renderComment(report, options, env, pr.head.sha);
    const body = JSON.stringify({ body: [marker, stamp, text].join("\n") });
    if (previous) await api(`/issues/comments/${previous.id}`, "PATCH", body);
    else await api(thread, "POST", body);
    return;
  }
  warn("Skipped PR comment after checking 1,000 comments.");
}
