# 4. Held-out seeds run once

Status: accepted

## Context

Tuning a simulator until its numbers look good is easy. Numbers that were tuned on cannot be trusted.

## Decision

- Dev seeds 1–3 are for tuning.
- Held-out seeds 1001–1005 ran once. The run writes `lab/heldout.lock` with the SHA-256 of `reports/heldout.json`.
- `lab heldout` refuses to run while the lock exists.
- CI checks the hash, the README block and the dashboard data against it.

## Consequences

- The README numbers are numbers nobody tuned against.
- A method change that needs new held-out numbers needs an ADR and an explicit `--force`.
