# Task: add an interlock rule

Context: AGENTS.md invariants 1 and 5; SKILLS.md "Add an interlock rule".

Inputs: the rule in one sentence, the unit kinds it applies to, and the limit and where it comes from (grid code, OEM sheet, operating instruction).

Done when:
- `Interlocks.check` narrows or blocks, with the new `InterlockRule` listed in the decision;
- `InterlocksTest` covers inside and outside the limit;
- `./gradlew build` passes;
- `reports/dev.md` is regenerated and the change is described in the PR.
