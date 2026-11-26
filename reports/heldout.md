Heldout run: 5 seeds × 365 days, one-minute steps, every value and set-point an encoded IEC 104 APDU. Mean ± sd across seeds.

| Design | Imbalance energy (MWh/yr) | Imbalance cost (€k/yr, simulated) | Unsafe commands | Protective trips | Missed set-points | Faults detected | Detection median / p95 |
|---|---:|---:|---:|---:|---:|---:|---:|
| Status quo: 5-min polling, re-dispatch each poll, no interlocks | 13,209 ± 365 | 1,487 ± 60 | 5,211 ± 127 | 1,525 ± 67 | 20 ± 15 | 77 % | 1 / 4 min |
| Event-driven telemetry, 1-min re-dispatch, no interlocks | 13,351 ± 452 | 1,560 ± 58 | 9,340 ± 265 | 1,912 ± 34 | 85 ± 66 | 77 % | 1 / 1 min |
| Platform: event-driven + interlocks + health | 8,107 ± 355 | 920 ± 45 | 1 ± 1 | 1 ± 1 | 8 ± 2 | 100 % | 1 / 3 min |
| Ablation: platform logic on 5-min polling | 9,484 ± 367 | 1,046 ± 43 | 8 ± 9 | 2 ± 1 | 4 ± 2 | 84 % | 1 / 33 min |

Platform vs status quo: imbalance energy -39 %, imbalance cost -38 %.

Detection by fault kind (faults that started while the unit was healthy; median minutes to the first non-OK health state):

| Design | link cut | freeze | local mode | trip |
|---|---:|---:|---:|---:|
| Status quo: 5-min polling, re-dispatch each poll, no interlocks | 447/447, 1 min | 0/203 | 172/172, 2 min | 68/68, 2 min |
| Event-driven telemetry, 1-min re-dispatch, no interlocks | 431/431, 1 min | 0/199 | 166/166, 0 min | 62/62, 0 min |
| Platform: event-driven + interlocks + health | 476/476, 1 min | 219/219, 3 min | 194/194, 0 min | 82/82, 0 min |
| Ablation: platform logic on 5-min polling | 476/476, 1 min | 60/219, 61 min | 194/194, 2 min | 82/82, 2 min |
