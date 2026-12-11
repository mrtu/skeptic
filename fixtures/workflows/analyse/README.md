# analyse fixtures

For the analyse job's integration test (WF-5). Nothing here is netspring source.

- `make-repo.sh <dir>` commits `fixtures/minispring` into a new repository. PR 102 (`refs/pull/102/head`) branches
  from it, adds `Calculator#subtract(int,int)`, calls it from the REST handler `ExperimentController#updateExperiment`
  (`POST /api/experiments/{id}`), and edits `README.md`. Master gets a README change of its own, so the merge-base is
  the first commit. `.git/manifest.json` names the `base`, `master` and `pr102.head` SHAs.
- `skill/scripts/pr_context.sh` stands in for the skill's script: PR 102, open, based on master. It calls neither
  `gh` nor `git`.
