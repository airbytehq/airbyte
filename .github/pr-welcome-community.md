## 👋 Welcome to Airbyte!

Thank you for your contribution from **{{ .repo_name }}**! We're excited to have you in the Airbyte Community.

If you have any questions, feel free to ask in the PR comments or join our [Slack community](https://join.slack.com/t/airbytehq/shared_invite/zt-497lmcwfo-rVj8NkG94vnVZV9H6wIkkg).

<details>
<summary><b>💡 Show Tips and Tricks</b></summary>

### PR Slash Commands

As needed or by request, Airbyte Maintainers can execute the following slash commands on your PR:

- `/format-fix` - Fixes most formatting issues.
- `/bump-version` - Bumps connector versions.
- `/run-connector-tests` - Runs connector tests.
- `/run-cat-tests` - Runs CAT tests.
- `/run-regression-tests` - Runs regression tests for the modified connector(s).
- `/build-connector-images` - Builds and publishes a pre-release docker image for the modified connector(s).
- `/publish-connectors-prerelease` - Publishes a pre-release build for one connector (tagged as `{version}-preview.{git-sha}`). Add `dry-run=true` to build without publishing.
- `/ai-review` - AI-powered PR review for connector safety and quality gates.
- `/ai-docs-review` - AI-powered documentation review for PRs with connector changes.
- `/ai-create-docs-pr` - Creates a documentation PR for connector changes.
- `/breaking-change-ready` - For breaking changes: checks that every breaking-change review conversation has a reply and is resolved, then pings the breaking-change reviewers in Slack for human review.
- `/force-merge reason="<A_GOOD_REASON>"` - Force merges the PR using admin privileges, bypassing CI checks. Requires a reason.

### Tips for Working with CI

1. **QA Checks** (`<connector> QA Checks`). Please pay attention to these, as they contain standard checks on the metadata.yaml file, docs requirements, etc. A failing QA check blocks the merge. If you need help resolving a QA check, please ask a maintainer.
   - Note: If you are creating a new connector, please be sure to replace the default `icon.svg` file with a suitable icon.
2. **Connector CI Tests.** Some failures here may be expected if your tests require credentials. Please review these results to ensure (1) unit tests are passing, if applicable, and (2) integration tests pass to the degree possible and expected.
3. **(Optional.) [BYO Connector Credentials](https://docs.airbyte.com/platform/connector-development/local-connector-development#managing-connector-secrets) for tests in your fork.** You can _optionally_ set up your fork with BYO credentials for your connector. This can significantly speed up your review, ensuring your changes are fully tested before the maintainers begin their review.

</details>

<details>
<summary><b>📚 Show Repo Guidance</b></summary>

### Helpful Resources

- _Maintainers: [AI-SDLC Docs](https://github.com/airbytehq/ai-skills/blob/main/docs/hydra/) (internal link)_
- [PR Guidelines](https://docs.airbyte.com/contributing-to-airbyte): Check our guidelines for contributions.
- [Breaking Changes Guide](https://docs.airbyte.com/platform/connector-development/connector-breaking-changes): Guide to breaking changes, migration guides, and upgrade deadlines.
- [Developing Connectors Locally](https://docs.airbyte.com/platform/connector-development/local-connector-development): Learn how to set up your environment and develop connectors locally.
- If you enable [BYO Connector Credentials](https://docs.airbyte.com/platform/connector-development/local-connector-development#managing-connector-secrets) within your fork, you can view your test results [here](https://github.com/{{ .repo_name }}/actions/workflows/run-connector-tests-command.yml):
  [![GitHub Actions Workflow Status](https://img.shields.io/github/actions/workflow/status/{{ .repo_name }}/run-connector-tests-command.yml?style=for-the-badge&label=Fork%20CI%20Status)](https://github.com/{{ .repo_name }}/actions/workflows/run-connector-tests-command.yml)

[📝 _Edit this welcome message._](https://github.com/airbytehq/airbyte/blob/master/.github/pr-welcome-community.md)

</details>
