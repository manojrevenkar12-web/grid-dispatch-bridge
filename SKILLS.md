# SKILLS.md

Repeatable tasks in this repository.

## Add an interlock rule

1. Add the rule to `InterlockRule` and the check to `Interlocks.check`. It may narrow or block, never widen.
2. Add a test in `InterlocksTest` for the boundary: just inside the limit, and just outside.
3. If the RTU should also count violations, add an `UnsafeKind` and the check in `PlantRtu.applySetpoint`.
4. Run `./gradlew lab --args=dev` and compare `reports/dev.md` with the previous version.

## Support a new ASDU type

1. Add it to `TypeId` with its element size and time-tag flag, then add encode and decode in `AsduCodec`.
2. Add a round-trip test with bytes taken from the standard or a protocol capture in `CodecTest`.
3. Decide how `ControlCentre.receive` stores it and how `Outstation` answers it.

## Add a plant

1. Add a `PlantSpec` to `Portfolio.default` with its own common address.
2. Give it a truth model in `World.advance` and a line in `World.plan`.
3. Add its RTU endpoint to `application.yml` and the Kubernetes ConfigMap.

## Change the lab method

1. Write an ADR in `docs/adr/` that says what changes and why.
2. Run the dev seeds. Held-out numbers change only with that ADR (see AGENTS.md, invariant 5).
