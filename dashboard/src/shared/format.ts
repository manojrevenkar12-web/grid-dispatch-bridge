const int = new Intl.NumberFormat("en-GB", { maximumFractionDigits: 0 });
const one = new Intl.NumberFormat("en-GB", { maximumFractionDigits: 1 });

export const fmtInt = (x: number) => int.format(x);
export const fmtOne = (x: number) => one.format(x);
export const fmtPct = (x: number) => `${x > 0 ? "+" : ""}${int.format(x)} %`;
export const fmtEurK = (x: number) => `€${int.format(x / 1000)}k`;
export const change = (x: number, base: number) => (100 * (x - base)) / base;
export const kindLabel = (k: string) => k.toLowerCase().replace("_", " ");
