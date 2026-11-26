export interface Stat {
  mean: number;
  sd: number;
}

export interface KindDetection {
  faults: number;
  detected: number;
  medianMin: number | null;
}

export interface DesignResult {
  design: string;
  label: string;
  seeds: number[];
  imbalanceMwh: Stat;
  imbalanceCostEur: Stat;
  imbalanceSharePct: Stat;
  missedSetpoints: Stat;
  unsafeCommands: Stat;
  unsafeByKind: Record<string, number>;
  protectiveTrips: Stat;
  commandsPerDay: Stat;
  wireKbPerDay: Stat;
  faults: number;
  faultsDetected: number;
  detectionMedianMin: number | null;
  detectionP95Min: number | null;
  detectionByKind: Record<string, KindDetection>;
}

export interface Incident {
  interval: string;
  deviationMwh: number;
  priceEurMwh: number;
  explanation: string;
}

export interface Results {
  split: string;
  days: number;
  generatedBy: string;
  designs: DesignResult[];
  platformIncidents: Incident[];
}
