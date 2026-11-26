# 2. Interlocks only narrow, and an unhealthy unit gets no command

Status: accepted

## Context

The optimiser wants to close the portfolio gap. The plant needs to stay inside its limits. When the data about a unit cannot be trusted (stale, bad quality, frozen, link down, recent refusal), any set-point is a guess.

## Decision

Every set-point passes `Interlocks.check`.

- The check can lower the set-point or block it, but never raise it.
- An unhealthy unit gets no command. The dispatcher plans it at its last measured power and gives the gap to the other units.
- Manual set-points use the same check. There is no override switch at runtime.

## Consequences

- The platform sends no unsafe set-point in the lab except in the minutes before a frozen value is detected.
- The price is some flexibility left unused near limits. In the lab that costs less than the trips it avoids.
