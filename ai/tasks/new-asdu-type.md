# Task: support a new ASDU type

Context: SKILLS.md "Support a new ASDU type".

Inputs: the type identification (for example M_ME_NB_1 = 11), the element layout, and whether it is time-tagged.

Done when:
- encode and decode exist, with a byte-level test from the standard or a capture;
- unknown variants (SQ=1, wrong length) are rejected with `ProtocolException`;
- `./gradlew build` passes.
