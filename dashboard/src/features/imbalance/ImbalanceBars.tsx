import { motion, useReducedMotion } from "framer-motion";
import { useState } from "react";
import { designColor, ordered, shortName } from "../../shared/designs";
import { fmtEurK, fmtInt } from "../../shared/format";
import type { DesignResult, Results } from "../../shared/types";
import { duration, ease, stagger } from "../../theme/motion";

export function ImbalanceBars({ data }: { data: Results }) {
  const reduce = useReducedMotion();
  const rows = ordered(data);
  const [hover, setHover] = useState<DesignResult | null>(null);
  const max = Math.max(...rows.map((r) => r.imbalanceMwh.mean + r.imbalanceMwh.sd)) * 1.08;
  const pct = (x: number) => `${(100 * x) / max}%`;
  return (
    <section aria-labelledby="imb-title">
      <h2 id="imb-title" className="section-title">
        Imbalance energy per year
      </h2>
      <p className="section-lede">
        |delivered − scheduled| summed over every quarter hour. Whiskers: ± 1 sd across seeds. The cost uses a simulated,
        symmetric imbalance price.
      </p>
      <div className="bars" onMouseLeave={() => setHover(null)}>
        {rows.map((r, i) => (
          <div className="bar-row" key={r.design} onMouseEnter={() => setHover(r)} onFocus={() => setHover(r)} tabIndex={0}>
            <span className="bar-label">{shortName[r.design]}</span>
            <div className="bar-track">
              <motion.div
                className="bar"
                style={{ width: pct(r.imbalanceMwh.mean), background: designColor[r.design], transformOrigin: "left" }}
                initial={reduce ? { opacity: 0 } : { scaleX: 0 }}
                animate={reduce ? { opacity: 1 } : { scaleX: 1 }}
                transition={{ duration: duration.emphasis, ease: ease.enter, delay: i * stagger }}
              />
              <span
                className="whisker"
                style={{ left: pct(r.imbalanceMwh.mean - r.imbalanceMwh.sd), width: pct(2 * r.imbalanceMwh.sd) }}
                aria-hidden
              />
              <span className="bar-value" style={{ left: pct(r.imbalanceMwh.mean + r.imbalanceMwh.sd) }}>
                {fmtInt(r.imbalanceMwh.mean)} MWh
              </span>
            </div>
          </div>
        ))}
        <div className="tooltip" aria-live="polite">
          {hover ? (
            <>
              <strong>{hover.label}</strong> · {fmtInt(hover.imbalanceMwh.mean)} ± {fmtInt(hover.imbalanceMwh.sd)} MWh ·{" "}
              {fmtEurK(hover.imbalanceCostEur.mean)} · {hover.imbalanceSharePct.mean.toFixed(1)} % of scheduled energy ·{" "}
              {fmtInt(hover.commandsPerDay.mean)} set-points a day
            </>
          ) : (
            <span className="muted">Hover or focus a bar for details.</span>
          )}
        </div>
      </div>
    </section>
  );
}
