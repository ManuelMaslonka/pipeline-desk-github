# CI Runner

IntelliJ IDEA plugin that runs GitHub Actions workflows and GitLab pipelines and shows their history.
It uses the accounts already set up in **Settings | Version Control | GitHub / GitLab** and stores no tokens.

## Use

1. Open the **CI Runner** tool window at the bottom. It lists the workflows of the open project's repository.
2. Double-click a workflow with a green arrow, or press **Run Workflow…**. Choose the branch, fill in the parameters, press **Run**.
3. The new run is selected and its jobs and steps update while it runs.

Filter the history by branch and status, or load older runs under the table. Double-click a run to open it in the browser.

Double-click a job to open its log in a new tab, a failed one at its first error. Double-click a step to open the log where
that step starts. Groups can be folded and **Find** works as in any editor. GitLab logs grow while the job runs; GitHub
publishes a log only when the job finishes.

Cancel and re-run are in the toolbar and in the context menu.

A greyed workflow has no `workflow_dispatch` trigger on the current or the default branch.
For GitLab the form offers pipeline inputs (17.10 and newer) and the variables described in `.gitlab-ci.yml`.

Other repositories can be added per project in **Settings | Version Control | CI Runner** or from the tool window's ⋮ menu.

## Build

```bash
./build.sh
```

Runs the tests and the JetBrains plugin verifier. The plugin is in `build/distributions/ci-runner.zip`;
install it with **Settings | Plugins | ⚙ | Install Plugin from Disk…**. It needs IntelliJ IDEA 2026.3.

The **Build** workflow on GitHub does the same without the verifier on every push to `master`, and can be started by hand.
Its artifact is the plugin zip, ready to install.
