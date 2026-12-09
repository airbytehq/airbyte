## 👋 Greetings, Airbyte Team Member!

Here are some helpful tips and reminders for your convenience.

<details>
<summary><b>💡 Show Tips and Tricks</b></summary>

### PR Slash Commands

Airbyte Maintainers (that's you!) can execute the following slash commands on your PR:

- 🛠️ Quick Fixes
  - `/format-fix` - Fixes most formatting issues.
  - `/bump-version` - Bumps connector versions, scraping `changelog` description from the PR title.
    - Bump types: `patch` (default), `minor`, `major`, `major_rc`, `rc`, `promote`.
    - The `rc` type is a smart default: applies `minor_rc` if stable, or bumps the RC number if already RC.
    - The `promote` type strips the RC suffix to finalize a release.
    - Example: `/bump-version type=rc` or `/bump-version type=minor`
  - `/bump-progressive-rollout-version` - Alias for `/bump-version type=rc`. Bumps with an RC suffix and enables progressive rollout.
- ❇️ AI Testing and Review (internal link: [AI-SDLC Docs](https://github.com/airbytehq/ai-skills/blob/main/docs/hydra/)):
  - `/ai-prove-fix` - Runs prerelease readiness checks, including testing against customer connections.
  - `/ai-canary-prerelease` - Rolls out prerelease to 5-10 connections for canary testing.
  - `/ai-review` - AI-powered PR review for connector safety and quality gates.
  - `/ai-breaking-change-review` - Step 1 for a connector breaking change. Reviews whether the change needs to be breaking, destination data-loss risk, and whether the migration guide, metadata message, and docs let users upgrade safely. Opens one conversation on the PR for each item the author needs to handle.
  - `/breaking-change-ready` - Step 2, after you've replied to and resolved each of those conversations. Checks that every one has a reply and is resolved, then pings the breaking-change reviewers in Slack for human review.
- 📝 AI Documentation:
  - `/ai-docs-review` - AI-powered documentation review for PRs with connector changes.
  - `/ai-create-docs-pr` - Creates a documentation PR for connector changes, stacked on the current PR.
- 🚀 Connector Releases:
  - `/publish-connectors-prerelease` - Publishes a pre-release build for one connector (tagged as `{version}-preview.{git-sha}`). Add `dry-run=true` to build without publishing.
  - `/enable-autopilot-rollouts` - Enables autopilot progressive rollouts for the modified connector(s) in the PR, remediating "autopilot rollouts not enabled for `{connector-name}`" auto-merge blockers. Sets `defaultRolloutMode: autopilot` and `enableProgressiveRollout: true`, preserving any existing `autopilotConfig`.
    - Optional args: `connector=<CONNECTOR_NAME>` (defaults to the modified connectors in the PR), `strategy=fast|slow|default` (defaults to `fast`).
    - Example: `/enable-autopilot-rollouts` or `/enable-autopilot-rollouts connector=source-faker strategy=slow`
- ☕️ JVM connectors:
  - `/update-connector-cdk-version connector=<CONNECTOR_NAME>` - Updates the specified connector to the latest CDK version.
    Example: `/update-connector-cdk-version connector=destination-bigquery`
- 🐍 Python connectors:
  - `/poe connector source-example lock` - Run the Poe `lock` task on the `source-example` connector, committing the results back to the branch.
  - `/poe source example lock` - Alias for `/poe connector source-example lock`.
  - `/poe source example use-cdk-branch my/branch` - Pin the `source-example` CDK reference to the branch name specified.
  - `/poe source example use-cdk-latest` - Update the `source-example` CDK dependency to the latest available version.
- ⚙️ Admin commands:
  - `/force-merge reason="<REASON>"` - Force merges the PR using admin privileges, bypassing CI checks. Requires a reason.
    Example: `/force-merge reason="CI is flaky, tests pass locally"`

</details>

<details>
<summary><b>📚 Show Repo Guidance</b></summary>

### Helpful Resources

- [Breaking Changes Guide](https://docs.airbyte.com/platform/connector-development/connector-breaking-changes) - Breaking changes, migration guides, and upgrade deadlines
- [Developing Connectors Locally](https://docs.airbyte.com/platform/connector-development/local-connector-development)
- [Managing Connector Secrets](https://docs.airbyte.com/platform/connector-development/local-connector-development#managing-connector-secrets)
- [On-Demand Regression Tests](https://github.com/airbytehq/airbyte/actions/workflows/regression_tests.yml)
- [`#connector-ci-issues`](https://airbytehq-team.slack.com/archives/C05KSGM8MNC)
- [`#connector-publish-updates`](https://airbytehq-team.slack.com/archives/C056HGD1QSW)
- [`#connector-build-statuses`](https://airbytehq-team.slack.com/archives/C02TYE9QL9M)

[📝 _Edit this welcome message._](https://github.com/airbytehq/airbyte/blob/master/.github/pr-welcome-internal.md)

</details>
