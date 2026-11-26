import { render, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { afterEach, describe, expect, it, vi } from "vitest";
import App from "./App";
import type { DesignResult, Results } from "./shared/types";

const kinds = (freeze: [number, number, number | null]) => ({
  LINK_CUT: { faults: 10, detected: 10, medianMin: 1 },
  FREEZE: { faults: freeze[0], detected: freeze[1], medianMin: freeze[2] },
  LOCAL_MODE: { faults: 5, detected: 5, medianMin: 0 },
  TRIP: { faults: 3, detected: 3, medianMin: 0 },
});

const design = (design: string, imbalance: number, unsafe: number, freeze: [number, number, number | null]): DesignResult => ({
  design,
  label: design,
  seeds: [1001, 1002],
  imbalanceMwh: { mean: imbalance, sd: 100 },
  imbalanceCostEur: { mean: imbalance * 110, sd: 1000 },
  imbalanceSharePct: { mean: 2, sd: 0.1 },
  missedSetpoints: { mean: 3, sd: 1 },
  unsafeCommands: { mean: unsafe, sd: 1 },
  unsafeByKind: {},
  protectiveTrips: { mean: unsafe / 4, sd: 1 },
  commandsPerDay: { mean: 400, sd: 1 },
  wireKbPerDay: { mean: 500, sd: 1 },
  faults: 28,
  faultsDetected: 18 + freeze[1],
  detectionMedianMin: 1,
  detectionP95Min: 3,
  detectionByKind: kinds(freeze),
});

const results: Results = {
  split: "heldout",
  days: 365,
  generatedBy: "./gradlew lab --args=heldout",
  designs: [
    design("polling", 13000, 5000, [10, 0, null]),
    design("event", 13500, 9000, [10, 0, null]),
    design("platform", 8000, 2, [10, 10, 3]),
    design("platform-polling", 9500, 5, [10, 4, 70]),
  ],
  platformIncidents: [
    { interval: "2026-05-15T19:45:00Z", deviationMwh: -9.2, priceEurMwh: 700.8, explanation: "Short by 9.2 MWh while hydro-01 was tripped." },
    { interval: "2026-02-01T08:00:00Z", deviationMwh: 4.1, priceEurMwh: 90, explanation: "Long by 4.1 MWh." },
  ],
};

function mockFetch(response: () => Promise<Response>) {
  vi.stubGlobal("fetch", vi.fn(response));
}

afterEach(() => vi.unstubAllGlobals());

describe("dashboard", () => {
  it("shows a loading state, then the headline numbers", async () => {
    mockFetch(async () => new Response(JSON.stringify(results)));
    render(<App />);
    expect(screen.getByRole("status")).toBeInTheDocument();
    expect(await screen.findByText("-38 %")).toBeInTheDocument();
    const headline = screen.getByRole("region", { name: "Headline results" });
    expect(within(headline).getByText("100 %")).toBeInTheDocument();
    expect(within(headline).getByText(/status quo caught 0 of 10/)).toBeInTheDocument();
    expect(screen.getByText(/Held-out seeds 1001, 1002/)).toBeInTheDocument();
  });

  it("puts each design in its cell of the 2 x 2", async () => {
    mockFetch(async () => new Response(JSON.stringify(results)));
    render(<App />);
    const table = await screen.findByRole("table", { name: /telemetry and safety/ });
    expect(table).toHaveTextContent("Status quo");
    expect(table).toHaveTextContent("Platform on polling");
    expect(table).toHaveTextContent("5,000");
  });

  it("shows an error with a retry that loads again", async () => {
    let calls = 0;
    mockFetch(async () => (++calls === 1 ? new Response("nope", { status: 500 }) : new Response(JSON.stringify(results))));
    render(<App />);
    expect(await screen.findByRole("alert")).toHaveTextContent("HTTP 500");
    await userEvent.click(screen.getByRole("button", { name: "Try again" }));
    await waitFor(() => expect(screen.queryByRole("alert")).not.toBeInTheDocument());
    expect(await screen.findByText("-38 %")).toBeInTheDocument();
  });

  it("shows the empty state when no designs were run", async () => {
    mockFetch(async () => new Response(JSON.stringify({ ...results, designs: [], platformIncidents: [] })));
    render(<App />);
    expect(await screen.findByText("No results yet.")).toBeInTheDocument();
  });

  it("opens an incident to read the desk assistant's explanation", async () => {
    mockFetch(async () => new Response(JSON.stringify(results)));
    render(<App />);
    expect(await screen.findByText(/hydro-01 was tripped/)).toBeInTheDocument();
    await userEvent.click(screen.getByRole("button", { name: /2026-02-01/ }));
    expect(await screen.findByText("Long by 4.1 MWh.")).toBeInTheDocument();
  });
});
