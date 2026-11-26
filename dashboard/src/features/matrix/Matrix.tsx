import { motion, useReducedMotion } from "framer-motion";
import { byName, designColor, shortName } from "../../shared/designs";
import { fmtInt } from "../../shared/format";
import type { DesignResult, Results } from "../../shared/types";
import { duration, ease } from "../../theme/motion";

/** The experiment as a 2 x 2: telemetry (rows) by safety layer (columns). */
const CELLS: { design: string; row: string; col: string }[] = [
  { design: "polling", row: "5-min polling", col: "No interlocks" },
  { design: "platform-polling", row: "5-min polling", col: "Interlocks + health" },
  { design: "event", row: "Event-driven, time-tagged", col: "No interlocks" },
  { design: "platform", row: "Event-driven, time-tagged", col: "Interlocks + health" },
];

function Cell({ d }: { d: DesignResult }) {
  const reduce = useReducedMotion();
  const unsafe = d.unsafeCommands.mean;
  return (
    <motion.article
      className="cell"
      style={{ borderTopColor: designColor[d.design] }}
      whileHover={reduce ? undefined : { y: -2 }}
      transition={{ duration: duration.quick, ease: ease.move }}
    >
      <h3 className="cell-title">{shortName[d.design]}</h3>
      <dl className="cell-stats">
        <div>
          <dt>Imbalance</dt>
          <dd>{fmtInt(d.imbalanceMwh.mean)} MWh</dd>
        </div>
        <div>
          <dt>Unsafe commands</dt>
          <dd className={unsafe > 10 ? "alarm" : "ok"}>{fmtInt(unsafe)}</dd>
        </div>
        <div>
          <dt>Protective trips</dt>
          <dd className={d.protectiveTrips.mean > 10 ? "alarm" : "ok"}>{fmtInt(d.protectiveTrips.mean)}</dd>
        </div>
        <div>
          <dt>Faults detected</dt>
          <dd>{fmtInt((100 * d.faultsDetected) / Math.max(1, d.faults))} %</dd>
        </div>
      </dl>
    </motion.article>
  );
}

export function Matrix({ data }: { data: Results }) {
  return (
    <section aria-labelledby="matrix-title">
      <h2 id="matrix-title" className="section-title">
        Telemetry × safety layer
      </h2>
      <p className="section-lede">
        Faster telemetry alone does not help: without interlocks the battery is driven into its cell limits, its management
        system trips it, and the flexibility is gone when it is needed. Per year, mean of the held-out seeds.
      </p>
      <div className="matrix" role="table" aria-label="Designs by telemetry and safety layer">
        <div className="matrix-corner" />
        <div className="matrix-head" role="columnheader">No interlocks</div>
        <div className="matrix-head" role="columnheader">Interlocks + health</div>
        {["5-min polling", "Event-driven, time-tagged"].map((row) => (
          <div className="matrix-row" role="row" key={row}>
            <div className="matrix-rowhead" role="rowheader">
              {row}
            </div>
            {CELLS.filter((c) => c.row === row).map((c) => {
              const d = byName(data, c.design);
              return d ? <Cell key={c.design} d={d} /> : <div key={c.design} className="cell cell-empty">no data</div>;
            })}
          </div>
        ))}
      </div>
    </section>
  );
}
