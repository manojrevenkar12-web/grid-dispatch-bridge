# 3. Time-tagged cyclic telemetry, not polling

Status: accepted

## Context

A frozen RTU acquisition keeps answering interrogations with its last values, flagged good.

- **Polling.** The frame is fresh every 5 minutes, so the age of the value looks fine.
- **Time-tagged reports.** M_ME_TF_1 and M_SP_TB_1 carry the acquisition time (CP56Time2a), so an old time tag stands out.

## Decision

- RTUs report every minute with time tags.
- Health judges age by the time tag (`PointValue.sourceAge`), not by arrival.
- General interrogation stays as an integrity check every 15 minutes.

## Consequences

- About 1.8 times the bytes of 5-minute polling (see the `wireKbPerDay` field in `reports/heldout.json`).
- In the lab, frozen values are detected in a median of 3 minutes. On polling, only the plausibility check catches some of them, after more than an hour.
