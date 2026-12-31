import test from "node:test";
import assert from "node:assert/strict";
import { mkdtempSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { commentOnPullRequest } from "../src/comment.js";
import { renderComment } from "../src/render-comment.js";

const env = {
  GITHUB_EVENT_NAME: "pull_request",
  GITHUB_API_URL: "https://api.example.invalid",
  GITHUB_SERVER_URL: "https://example.invalid",
  GITHUB_REPOSITORY: "owner/project",
  GITHUB_WORKFLOW_REF: "owner/project/.github/workflows/test.yml@refs/pull/7/merge",
  GITHUB_JOB: "check",
  GITHUB_RUN_ID: "123",
  GITHUB_RUN_NUMBER: "12",
  GITHUB_RUN_ATTEMPT: "2",
};
const options = { policy: "on-failure", id: "sample", detail: "counts", token: "dummy" };
const failure = {
  outcome: "failure",
  diagnostics: [{
    severity: "error", message: "@team <img>", context: ["</pre>"],
    location: { path: "src/A B.kt", line: 3 },
  }],
};
const success = { outcome: "success", diagnostics: [] };

function fixture(repo = env.GITHUB_REPOSITORY) {
  const file = join(mkdtempSync(join(tmpdir(), "diagnostics-pr-")), "event.json");
  const pr = { number: 7, state: "open", head: { sha: "abcdef123", repo: { full_name: repo } } };
  writeFileSync(file, JSON.stringify({ pull_request: pr }));
  const comments = [];
  const calls = [];
  async function request(url, { method, body }) {
    calls.push(method);
    if (method === "POST") comments.push({ id: 2, user: { login: "github-actions[bot]" }, ...JSON.parse(body) });
    if (method === "PATCH") {
      assert.match(url, /issues\/comments\/2$/);
      comments.find((c) => c.id === 2).body = JSON.parse(body).body;
    }
    return { ok: true, json: async () => url.endsWith("/pulls/7") ? pr : comments };
  }
  const run = (report, inputs, vars) => commentOnPullRequest(
    report, { ...options, ...inputs }, { ...env, GITHUB_EVENT_PATH: file, ...vars }, request,
  );
  return { calls, comments, pr, run };
}

test("on-failure creates once and refreshes on missing and successful builds", async () => {
  const { comments, run } = fixture();
  await run(success);
  assert.equal(comments.length, 0);
  await run(failure);
  assert.match(comments[0].body, /Build failed/);
  assert.doesNotMatch(comments[0].body, /team/);
  comments.unshift({ id: 1, user: { login: "someone" }, body: comments[0].body });
  await run({ state: "missing" });
  assert.match(comments[1].body, /unavailable/);
  await run(success);
  assert.match(comments[1].body, /Build successful/);
  assert.equal(comments.length, 2);
});

test("skips forks, stale heads, older runs and older attempts", async () => {
  const fork = fixture("other/repo");
  await fork.run(failure);
  assert.deepEqual(fork.calls, []);
  const { calls, run, pr } = fixture();
  await run(success, { policy: "always" });
  await run(failure, {}, { GITHUB_RUN_NUMBER: "11" });
  await run(failure, {}, { GITHUB_RUN_ATTEMPT: "1" });
  pr.head.sha = "different";
  await run(failure);
  assert.equal(calls.filter((m) => m === "POST").length, 1);
  assert.ok(!calls.includes("PATCH"));
});

test("separates matrix identifiers and workflow files", async () => {
  const { run, comments } = fixture();
  await run(failure);
  await run(failure, { id: "another" });
  await run(failure, {}, { GITHUB_WORKFLOW_REF: "owner/project/other.yml@refs/pull/7/merge" });
  assert.equal(comments.length, 3);
});

test("bounds complete rows and escapes captured text in expandable details", () => {
  const report = { ...failure, diagnostics: Array(500).fill(failure.diagnostics[0]) };
  const body = renderComment(report, { ...options, detail: "context", limit: 500 }, env, "abc1234");
  assert.match(body, /blob\/abc1234\/src\/A%20B.kt#L3/);
  assert.doesNotMatch(body, /@team|<img>/);
  assert.match(body, /Showing \d+ of 500/);
  assert.ok(Buffer.byteLength(body) < 60000);
  assert.equal(body.match(/<details>/g).length, body.match(/<\/details>/g).length);
});

test("a failed step with a conflicting report omits unconfirmed diagnostics", async () => {
  const { run, comments } = fixture();
  await run({ ...failure, outcome: "success" }, { step: "failure", detail: "messages" });
  assert.match(comments[0].body, /Step and report disagree/);
  assert.doesNotMatch(comments[0].body, /team|1 error/);
});
