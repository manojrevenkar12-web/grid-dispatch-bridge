Dev run: 3 seeds × 365 days, one-minute steps, every value and set-point an encoded IEC 104 APDU. Mean ± sd across seeds.

| Design | Imbalance energy (MWh/yr) | Imbalance cost (€k/yr, simulated) | Unsafe commands | Protective trips | Missed set-points | Faults detected | Detection median / p95 |
|---|---:|---:|---:|---:|---:|---:|---:|
| Status quo: 5-min polling, re-dispatch each poll, no interlocks | 13,379 ± 339 | 1,500 ± 35 | 5,131 ± 205 | 1,530 ± 7 | 47 ± 59 | 73 % | 1 / 4 min |
| Event-driven telemetry, 1-min re-dispatch, no interlocks | 13,631 ± 95 | 1,577 ± 21 | 9,274 ± 432 | 1,928 ± 10 | 277 ± 263 | 73 % | 1 / 1 min |
| Platform: event-driven + interlocks + health | 8,287 ± 618 | 932 ± 66 | 0 ± 0 | 1 ± 1 | 7 ± 1 | 100 % | 1 / 3 min |
| Ablation: platform logic on 5-min polling | 9,696 ± 550 | 1,061 ± 61 | 6 ± 2 | 2 ± 1 | 4 ± 2 | 83 % | 1 / 77 min |

Platform vs status quo: imbalance energy -38 %, imbalance cost -38 %.

Detection by fault kind (faults that started while the unit was healthy; median minutes to the first non-OK health state):

| Design | link cut | freeze | local mode | trip |
|---|---:|---:|---:|---:|
| Status quo: 5-min polling, re-dispatch each poll, no interlocks | 254/254, 1 min | 0/153 | 107/107, 2 min | 53/53, 2 min |
| Event-driven telemetry, 1-min re-dispatch, no interlocks | 249/249, 1 min | 0/147 | 103/103, 0 min | 52/52, 0 min |
| Platform: event-driven + interlocks + health | 278/278, 1 min | 166/166, 3 min | 114/114, 0 min | 60/60, 0 min |
| Ablation: platform logic on 5-min polling | 280/280, 1 min | 59/167, 67 min | 114/114, 2 min | 60/60, 2 min |
