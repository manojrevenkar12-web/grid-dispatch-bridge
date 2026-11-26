# 1. The IEC 104 link layer is a pure state machine

Status: accepted

## Context

The link layer's correctness lives in its timers and windows:

- t1 (15 s) closes a connection whose I-frames are not acknowledged;
- t2 (10 s) forces an acknowledgement;
- t3 (20 s) tests an idle link;
- k = 12 caps the unacknowledged frames, and w = 8 forces an acknowledgement.

Socket code with real sleeps tests these badly and slowly.

## Decision

`LinkSession` takes the current time as an argument and returns actions (send a frame, deliver an ASDU, close). Sockets and threads live in `TcpLink`, which only feeds bytes in and writes frames out.

## Consequences

- Timer tests are exact to the millisecond and run in microseconds.
- The lab can push a year of traffic for four plants through the real link layer in about 15 s per design and seed.
- The TCP transport is small enough to review in one sitting.
