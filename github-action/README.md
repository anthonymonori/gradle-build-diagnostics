# Gradle Build Diagnostics Action

Adds a small diagnostics table to a GitHub Actions job summary. It reads the latest run produced by
the Gradle Build Diagnostics plugin and does not change the build result.

Use it in the same job as Gradle, after the build command, so its files are still on the runner:

```yaml
- id: gradle
  run: ./gradlew check

- name: Summarize build diagnostics
  if: always()
  uses: anthonymonori/gradle-build-diagnostics/github-action@<version>
  with:
    annotations: true
    build-outcome: ${{ steps.gradle.outcome }}
```

## Inputs

| Input              | Default                     | Meaning                                                                          |
|--------------------|-----------------------------|----------------------------------------------------------------------------------|
| `report-directory` | `.gradle/build-diagnostics` | Plugin output base directory.                                                    |
| `run-id`           | latest                      | Select one plugin run explicitly. A missing run never falls back to another run. |
| `build-outcome`    | empty                       | Compare the Gradle step outcome with the report and flag a mismatch.             |
| `pr-comment`       | `disabled`                  | Use `on-failure` or `always` to enable PR comments. |
| `comment-id`       | `default`                   | Stable label for a report within a job. |
| `comment-detail`   | `counts`                    | Choose `counts`, `messages` or `context`. |
| `github-token`     | empty                       | Pass `${{ github.token }}` for PR comments.                                      |
| `annotations`      | `false`                     | Emit guarded workflow annotations for exact source locations.                    |
| `max-diagnostics`  | `20`                        | Maximum entries per summary or comment table.                                            |
| `max-annotations`  | `10`                        | Maximum annotations added to the workflow check.                                 |

The action exits successfully if the plugin is not applied or no artifact exists. It reports that
case in the job summary. It ignores malformed JSONL records and unsupported future event types,
while clearly showing that fact in the summary.

Annotations never use parser output with ambiguous attribution. They require an exact attribution,
a positive line number, and a source path inside the repository.

## Concurrent builds

For overlapping builds, give each Gradle invocation a private output directory with
`-PbuildDiagnostics.outputBaseDirectory=.gradle/diagnostics/<unique-id>` and pass
the same directory as `report-directory`. If you already recorded the plugin's run ID
at startup, pass it as `run-id` to bypass `latest.json`. This is distinct from GitHub's workflow run ID.
The Action exposes `run-id`, `run-directory`, `state`, `outcome`, `error-count` and `warning-count`.
The recorded outcome stays empty for incomplete reports.

## PR comments

Grant the job `contents: read` and `pull-requests: write`, then add these inputs:

```yaml
with:
  pr-comment: on-failure
  build-outcome: ${{ steps.gradle.outcome }}
  github-token: ${{ github.token }}
```

With `on-failure`, the first failure creates a comment. Later builds update it even when
they succeed or the report is missing. Use `always` to comment from the first build.
The Action skips forks and checks the current PR head before writing. If GitHub rejects
the update, the job summary is still available.

By default the comment shows the result, counts and links to the run and commit.
Use `messages` to include tasks, source links and diagnostic messages. Use `context`
to also include expandable excerpts. Only enable these if the output is safe for PR readers.

Each workflow file and job gets its own comment. For matrix jobs, set a distinct
`comment-id` such as `gradle-${{ matrix.gradle }}` for each combination. Use a separate
report directory per build and cancel superseded runs to avoid competing updates.
