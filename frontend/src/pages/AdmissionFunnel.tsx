import type { AdmissionFunnel, FunnelRow } from '../api/types';
import { useApiResource } from '../app/useApiResource';

const SOURCES: Record<string, string> = {
  WALK_IN: 'Walked in',
  PHONE: 'Phone',
  WEBSITE: 'Website',
  REFERRAL: 'Referral',
  OTHER: 'Other',
};

function Rows({ title, rows }: { title: string; rows: FunnelRow[] }) {
  return (
    <table className="table">
      <caption>{title}</caption>
      <thead>
        <tr>
          <th scope="col">{title.startsWith('By source') ? 'Source' : 'Grade'}</th>
          <th scope="col">Enquiries</th>
          <th scope="col">Applied</th>
          <th scope="col">Offered</th>
          <th scope="col">Enrolled</th>
          <th scope="col">Lost</th>
          <th scope="col">Enrolled share</th>
        </tr>
      </thead>
      <tbody>
        {rows.map((r) => (
          <tr key={r.key}>
            <th scope="row">{SOURCES[r.label] ?? r.label}</th>
            <td>{r.enquiries}</td>
            <td>{r.applied}</td>
            <td>{r.offered}</td>
            <td>{r.enrolled}</td>
            <td>{r.lost}</td>
            <td>{r.conversionPercent === null ? '-' : `${r.conversionPercent}%`}</td>
          </tr>
        ))}
      </tbody>
    </table>
  );
}

/** B160: where enquiries come from and how far they get. */
export function FunnelReport({ yearId }: { yearId: string }) {
  const [funnel] = useApiResource<AdmissionFunnel>(`/api/v1/academic-years/${yearId}/admission-funnel`);
  if (funnel.status !== 'ready' || funnel.data.total.enquiries === 0) return null;
  const f = funnel.data;
  return (
    <section aria-labelledby="funnel-h">
      <h2 id="funnel-h">Enquiry funnel</h2>
      <p className="muted">
        {f.total.enquiries} enquiries, {f.total.enrolled} enrolled
        {f.total.conversionPercent === null ? '' : ` (${f.total.conversionPercent}%)`}.
      </p>
      <Rows title="By source" rows={f.bySource} />
      <Rows title="By grade" rows={f.byGrade} />
    </section>
  );
}
