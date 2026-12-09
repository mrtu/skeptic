# index fixtures

For the index job tests (WF-4). Nothing here is netspring source.

- `make-repo.sh <dir>` commits `fixtures/minispring` into a new repository: master is minispring plus a README
  change, PR 101 (`refs/pull/101/head`) branches from the first commit and adds `Calculator#subtract(int,int)`.
  `.git/manifest.json` names the `base`, `master` and `pr101.head` SHAs.
- `skill/scripts/pr_context.sh` stands in for the skill's script: PR 101, open, based on master. It calls neither
  `gh` nor `git`.
