# Pipeline Desk for GitHub

IntelliJ IDEA plugin that runs GitHub Actions workflows and GitLab pipelines, and shows their history, timeline and logs.
It uses the accounts already set up in **Settings | Version Control | GitHub / GitLab** and stores no tokens.

## Use

The **Pipeline Desk for GitHub** tool window at the bottom reads from left to right:

1. **Workflows** of the open project's repository. Double-click one with a green arrow, or press **Run Workflow…**, choose the
   branch, fill in the parameters and press **Run**. The new run is selected and opened, and updates while it runs.
2. **History**: click a run to open its jobs, click a job to open its steps (or use → and ←). A failed or running job opens
   by itself. Filter by branch and status, or load older runs under the table.
3. **The selected run**: who started it, and its jobs and steps on a common time axis.

Double-click a job, or press Enter, to open its log in a new tab, a failed one at its first error. Double-click a step to open
the log where that step starts. The steps are also listed next to the log, a click jumps to them. Groups can be folded and
**Find** works as in any editor. GitLab logs grow while the job runs; GitHub publishes a log only when the job finishes,
until then the tab shows the steps.

Cancel and re-run are in the toolbar and in the context menu.

A greyed workflow has no `workflow_dispatch` trigger on the current or the default branch.
For GitLab the form offers pipeline inputs (17.10 and newer) and the variables described in `.gitlab-ci.yml`.

Other repositories can be added per project in **Settings | Version Control | Pipeline Desk for GitHub** or from the tool window's ⋮ menu.

## Build

```bash
./build.sh
```

Runs the tests and the JetBrains plugin verifier. The plugin is in `build/distributions/pipeline-desk-github.zip`;
install it with **Settings | Plugins | ⚙ | Install Plugin from Disk…**. It needs IntelliJ IDEA 2026.3.
The tests also save pictures of the tool window to `build/snapshots`.

The **Test Pipeline Desk for GitHub** workflow does the same on Linux and Windows on every pull request and push to `develop`,
and can be started by hand. Its artifact is the plugin zip, ready to install.

## Release

Work happens on `develop`; `master` holds what was released.

1. The first version is uploaded by hand, see [the listing](docs/marketplace.md).
2. For later versions, add a [Marketplace token](https://plugins.jetbrains.com/author/me/tokens) to the repository as the
   GitHub Actions secret `JETBRAINS_MARKETPLACE_TOKEN`.
3. Describe the changes in `<change-notes>` of `plugin.xml`; Marketplace shows them as *What's New*.
4. Run **Actions | Release Pipeline Desk for GitHub** and choose `patch`, `minor` or `major`, or `current` to keep the version
   that is already in `plugin.xml`. It merges `develop` into `master` with the new version, tests and builds that, pushes
   `master` with a tag and sends the ZIP to Marketplace, where JetBrains reviews it.

Never change the plugin ID `com.maslonka.pipeline-desk-github` after the first upload: Marketplace finds the plugin by it.

## License

[MIT](LICENSE)
