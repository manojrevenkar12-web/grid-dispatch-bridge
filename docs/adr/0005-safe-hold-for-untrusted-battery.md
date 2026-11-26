# 5. Safe hold for a battery whose data cannot be trusted; held-out re-run once

Status: accepted

## Context

The first held-out run (`reports/history/heldout-v1.*`) gave the platform 3.2 ± 1.3 protective battery trips and 1 ± 1 unsafe set-points a year. Instrumenting dev seeds 1 and 2 (not the held-out seeds) showed the cause. Three of four trips happened 43 to 121 minutes into a frozen acquisition.

- Health flagged the battery STALE after 3 minutes, and the dispatcher stopped commanding it, as ADR 2 says.
- But "no command" means the unit keeps executing its last set-point. A battery left discharging drained into its cell limit.

The fourth trip happened during local mode, when the site has control and the platform has none.

## Decision

`Interlocks.safeHold` handles a battery that is STALE or FROZEN_SUSPECT while its link is up and it is ready. The dispatcher walks it to 0 MW one ramp step per decision, starting from the last set-point it sent, because that is the only power figure it can trust. Hydro is held as before, because its reservoir is large and stopping it could break the minimum run time.

This changed the method after the held-out numbers had been seen, so:

- the held-out seeds were re-run once with `lab heldout --force --reason=...`;
- `lab/heldout.lock` records both runs;
- the first run's results stay in `reports/history/`.

## Consequences

- On dev seeds 1–3: protective trips 2 → 1 a year, unsafe set-points 0 → 0, imbalance energy +1.6 %, because the frozen battery no longer helps.
- The remaining trip is during local mode, which is outside the platform's authority.
