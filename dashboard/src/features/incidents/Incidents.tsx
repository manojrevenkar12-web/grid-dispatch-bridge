import { AnimatePresence, motion, useReducedMotion } from "framer-motion";
import { useState } from "react";
import { fmtOne } from "../../shared/format";
import type { Results } from "../../shared/types";
import { duration, ease } from "../../theme/motion";

export function Incidents({ data }: { data: Results }) {
  const reduce = useReducedMotion();
  const [open, setOpen] = useState<string | null>(data.platformIncidents[0]?.interval ?? null);
  return (
    <section aria-labelledby="inc-title">
      <h2 id="inc-title" className="section-title">
        Desk assistant: the costliest quarter hours under the platform
      </h2>
      <p className="section-lede">
        The explanation is written from a fact sheet built by code. With an API key a Claude model may phrase it; any
        number or unit it adds that is not in the facts sends the text back to this template.
      </p>
      {data.platformIncidents.length === 0 ? (
        <p className="muted">No interval deviated by more than 2 MWh.</p>
      ) : (
        <ul className="incidents">
          {data.platformIncidents.map((inc) => {
            const isOpen = open === inc.interval;
            return (
              <li key={inc.interval} className="incident">
                <button className="incident-head" aria-expanded={isOpen} onClick={() => setOpen(isOpen ? null : inc.interval)}>
                  <span className="mono">{inc.interval.replace("T", " ").replace(":00Z", " UTC")}</span>
                  <span className={inc.deviationMwh < 0 ? "alarm" : "ok"}>
                    {inc.deviationMwh < 0 ? "short" : "long"} {fmtOne(Math.abs(inc.deviationMwh))} MWh
                  </span>
                  <span className="muted">€{fmtOne(inc.priceEurMwh)}/MWh</span>
                </button>
                <AnimatePresence initial={false}>
                  {isOpen && (
                    <motion.p
                      className="incident-body"
                      initial={reduce ? { opacity: 0 } : { opacity: 0, height: 0 }}
                      animate={reduce ? { opacity: 1 } : { opacity: 1, height: "auto" }}
                      exit={reduce ? { opacity: 0 } : { opacity: 0, height: 0, transition: { duration: duration.quick, ease: ease.exit } }}
                      transition={{ duration: duration.standard, ease: ease.enter }}
                    >
                      {inc.explanation}
                    </motion.p>
                  )}
                </AnimatePresence>
              </li>
            );
          })}
        </ul>
      )}
    </section>
  );
}
