# AGENTS.md

Rules for anyone, human or agent, changing this repository.

## Invariants

1. **Nothing reaches a plant without passing `Interlocks.check`.** That covers the optimiser, manual set-points and any new path. If a new rule is needed, add it there with a test. It may narrow a set-point or block it; it never widens one.
2. **The link layer stays a pure state machine.** `LinkSession` takes time as a parameter and returns actions. No sockets, threads or `System.currentTimeMillis()` inside `iec104/LinkSession.kt`.
3. **The dispatcher only knows telemetry.** Nothing in `dispatch/` or `app/` may read `lab.PlantTruth`. Only the RTU (`PlantRtu`) sees the truth.
4. **The desk assistant is read-only.** An explainer gets a `FactSheet` and returns text. It gets no repository, no gateway and no publisher. Model output goes through `Grounding.check`; on failure the template text is used.
5. **Held-out seeds run once.** Tune on dev seeds. Never delete or edit `lab/heldout.lock`, `reports/heldout.*` or the README results block by hand. If the held-out numbers must change because the method changed, say so in the commit message and in an ADR.
6. **Reports are generated.** `reports/*`, the README block between the lab markers and `dashboard/public/data/results.json` come from `./gradlew lab`.
7. **Settings live in configuration**: `config/lab.properties` for the lab, `application.yml` for the service. No magic numbers in the dashboard: use the tokens in `dashboard/src/theme/tokens.css`.

## Commands

| Task | Command |
|---|---|
| Build and all JVM tests | `./gradlew build` |
| Lab smoke run | `./gradlew lab --args=smoke` |
| Dev lab | `./gradlew lab --args=dev` |
| Check generated files | `./gradlew lab --args=check` |
| Dashboard | `cd dashboard && npm ci && npm run typecheck && npm test && npm run build` |
| Kubernetes manifests | `kustomize build deploy/k8s/overlays/prod \| kubeconform -strict -` |

## Conventions

- Kotlin, 4-space indent, no wildcard imports. Tests use JUnit 5 with backtick names that state the behaviour.
- Protocol constants come from IEC 60870-5-101/104. Cite the clause or type name in a comment when it is not obvious.
- Power in MW, energy in MWh, time in epoch milliseconds inside the core; `Instant` at the edges.
- Commit messages say what changed and why. The author is Manoj Kumar Prakash.
