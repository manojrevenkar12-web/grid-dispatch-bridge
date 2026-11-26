import type { DesignResult, Results } from "./types";

/** Fixed design order and colour: colour follows the design, never its rank. */
export const DESIGN_ORDER = ["polling", "event", "platform-polling", "platform"] as const;

export const designColor: Record<string, string> = {
  platform: "var(--series-platform)",
  polling: "var(--series-polling)",
  event: "var(--series-event)",
  "platform-polling": "var(--series-platform-polling)",
};

export const shortName: Record<string, string> = {
  polling: "Status quo",
  event: "Event-driven only",
  "platform-polling": "Platform on polling",
  platform: "Platform",
};

export function byName(r: Results, name: string): DesignResult | undefined {
  return r.designs.find((d) => d.design === name);
}

export function ordered(r: Results): DesignResult[] {
  return DESIGN_ORDER.map((n) => byName(r, n)).filter((d): d is DesignResult => d !== undefined);
}
