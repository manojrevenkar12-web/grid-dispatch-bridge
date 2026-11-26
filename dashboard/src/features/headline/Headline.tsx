import { motion, useReducedMotion } from "framer-motion";
import { byName } from "../../shared/designs";
import { change, fmtInt, fmtPct } from "../../shared/format";
import type { Results } from "../../shared/types";
import { duration, ease, stagger } from "../../theme/motion";

interface Tile {
  label: string;
  value: string;
  detail: string;
}

export function Headline({ data }: { data: Results }) {
  const reduce = useReducedMotion();
  const base = byName(data, "polling");
  const platform = byName(data, "platform");
  if (!base || !platform) return null;
  const freeze = platform.detectionByKind.FREEZE;
  const baseFreeze = base.detectionByKind.FREEZE;
  const tiles: Tile[] = [
    {
      label: "Imbalance energy vs status quo",
      value: fmtPct(change(platform.imbalanceMwh.mean, base.imbalanceMwh.mean)),
      detail: `${fmtInt(platform.imbalanceMwh.mean)} vs ${fmtInt(base.imbalanceMwh.mean)} MWh a year`,
    },
    {
      label: "Unsafe set-points executed",
      value: fmtInt(platform.unsafeCommands.mean),
      detail: `a year, vs ${fmtInt(base.unsafeCommands.mean)} with polling and no interlocks`,
    },
    {
      label: "Frozen RTU values caught",
      value: `${fmtInt((100 * freeze.detected) / Math.max(1, freeze.faults))} %`,
      detail: `median ${freeze.medianMin ?? "–"} min; status quo caught ${baseFreeze.detected} of ${baseFreeze.faults}`,
    },
  ];
  return (
    <section className="headline" aria-label="Headline results">
      {tiles.map((t, i) => (
        <motion.div
          key={t.label}
          className="tile"
          initial={reduce ? { opacity: 0 } : { opacity: 0, y: 12 }}
          animate={{ opacity: 1, y: 0 }}
          transition={{ duration: duration.standard, ease: ease.enter, delay: i * stagger }}
        >
          <p className="tile-label">{t.label}</p>
          <p className="tile-value">{t.value}</p>
          <p className="tile-detail">{t.detail}</p>
        </motion.div>
      ))}
    </section>
  );
}
