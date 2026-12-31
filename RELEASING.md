# Releasing the Gradle plugin

1. Update [CHANGELOG.md](CHANGELOG.md) and merge the release changes into `main`.
2. Tag the verified commit with `vMAJOR.MINOR.PATCH` and push the tag. For example,
   pushing `v0.1.0` starts the [release workflow](.github/workflows/release.yml) for version `0.1.0`.
3. After the checks pass, confirm the tag and commit. **Approving the `release`
   environment publishes the plugin to the Gradle Plugin Portal.**
4. Check the [Portal listing](https://plugins.gradle.org/plugin/me.monori.gradle-build-diagnostics).
   The first release may need Portal approval.

## Retrying a release

If the run failed before publishing, start it again with the existing tag.
The same checks and approval apply.

```sh
gh workflow run release.yml --ref v0.1.0
```
