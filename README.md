# Pipeline Desk for GitHub

IntelliJ IDEA plugin that runs GitHub Actions workflows and GitLab pipelines, and shows their history, timeline and logs.
It uses the accounts already set up in **Settings | Version Control | GitHub / GitLab** and stores no tokens.

## Use

The **Pipeline Desk for GitHub** tool window at the bottom reads from left to right:

1. **Workflows** of the open project's repository, each with the state of its last run. Type above the list to find one; the menu
   **···** chooses another repository. Double-click a workflow, or press **Run**, choose the
   branch, fill in the parameters and press **Run**. The new run is selected, and updates while it runs.
2. **Run history** with the branch, the start and the duration of each run. Filter by branch and status, or load older runs under the table.
3. **The selected run**: its duration, finished jobs and result, and in tabs
   - **Timeline**: its jobs on a common time axis. A click (or → and ←) opens the steps of a job. The end of the log is below.
   - **Stages**: what its jobs waited for. GitHub tells the order only in the workflow file, so it is read from there; GitLab jobs follow their stages.
   - **Logs** of the selected job, or else of the failed one.
   - **Artifacts**, to download.

Double-click a job in the timeline or in the stages, or press Enter, to open its log in a new tab, a failed one at its first error. Double-click a step to open
the log where that step starts. The steps are also listed next to the log, a click jumps to them. Groups can be folded and
**Find** works as in any editor. GitLab logs grow while the job runs; GitHub publishes a log only when the job finishes,
until then the tab shows the steps.

Stop and rerun are in the toolbar and in the context menu.

A greyed workflow has no `workflow_dispatch` trigger on the current or the default branch.
For GitLab the form offers pipeline inputs (17.10 and newer) and the variables described in `.gitlab-ci.yml`.

Other repositories can be added per project in **Settings | Version Control | Pipeline Desk for GitHub** or with **Settings** in the toolbar.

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
