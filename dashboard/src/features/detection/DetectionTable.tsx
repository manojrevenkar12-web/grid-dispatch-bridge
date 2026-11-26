import { designColor, ordered, shortName } from "../../shared/designs";
import { kindLabel } from "../../shared/format";
import type { KindDetection, Results } from "../../shared/types";

const KINDS = ["LINK_CUT", "FREEZE", "LOCAL_MODE", "TRIP"] as const;

function Cell({ k }: { k: KindDetection | undefined }) {
  if (!k || k.faults === 0) return <td className="det det-none">–</td>;
  const share = k.detected / k.faults;
  const tone = share >= 0.99 ? "det-ok" : share > 0 ? "det-part" : "det-miss";
  return (
    <td className={`det ${tone}`}>
      <span className="det-share">
        {k.detected}/{k.faults}
      </span>
      <span className="det-time">{k.medianMin === null ? "not seen" : `median ${k.medianMin} min`}</span>
    </td>
  );
}

export function DetectionTable({ data }: { data: Results }) {
  return (
    <section aria-labelledby="det-title">
      <h2 id="det-title" className="section-title">
        Who notices what, and how fast
      </h2>
      <p className="section-lede">
        A frozen acquisition keeps reporting its last values as good. Polled values carry no time tag, so the age looks
        fine; time-tagged reports (M_ME_TF_1) show the old acquisition time within minutes.
      </p>
      <div className="table-wrap">
        <table className="det-table">
          <thead>
            <tr>
              <th scope="col">Design</th>
              {KINDS.map((k) => (
                <th scope="col" key={k}>
                  {kindLabel(k)}
                </th>
              ))}
            </tr>
          </thead>
          <tbody>
            {ordered(data).map((d) => (
              <tr key={d.design}>
                <th scope="row">
                  <span className="swatch" style={{ background: designColor[d.design] }} aria-hidden />
                  {shortName[d.design]}
                </th>
                {KINDS.map((k) => (
                  <Cell key={k} k={d.detectionByKind[k]} />
                ))}
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </section>
  );
}
