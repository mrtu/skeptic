---
id: XXX-1
milestone: M1
depends: []
module: xxx              # enables fixtures/xxx/** for this WP
owns:
  - "modules/xxx/**"
sec: false
status: todo             # todo, ready, in-progress, review, merged
---

**Goal:** one paragraph.

**Read:** DESIGN §..., IMPLEMENTATION §2-5 and §8, `modules/xxx/README.md`, `CLAUDE.md`.

**Consumes (do not edit):** ports from `core`, files in `contracts/`.

**Fakes:** from `testFixtures(project(":core"))`.

**Deliver:**

- ...

**Acceptance:**

- ...

**Out of scope:** ...

**Checks:** `CI=true ./gradlew :xxx:check`, `bin/check`, `bin/check-ownership XXX-1`.

**Report:** what was built, deviations from the design, contract change requests, follow-ups.
