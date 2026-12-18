# Contributing

View on [docs.airbyte.io](https://docs.airbyte.io/contributing-to-airbyte)

## GitHub Actions

Use exact release tags (for example, `@v4.6.2`) for new or updated external action
references in workflows and composite actions. Do not add SHA pins in source,
even when copying a reference from an existing step. The
[`actions.lock` file](https://docs.github.com/en/actions/concepts/security/workflow-dependency-lockfiles)
records the commit SHA and repository identity for each workflow dependency.
Use `$/` for same-repository composite actions with action dependencies so the
lockfile can follow them at the workflow's commit.

Install the GitHub CLI extension with `gh extension install github/gh-actions-lock`.
After adding a workflow or changing its action dependencies, run
`gh actions-lock --no-narrow` and commit `.github/workflows/actions.lock` with
your changes. Run `gh actions-lock --verify` to check coverage and verify the pins
against their source repositories.
