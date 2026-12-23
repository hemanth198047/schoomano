import { useState } from 'react';
import { ApiError, apiRequest } from '../api/client';
import type {
  AnalyticsAlert,
  AnalyticsOverview,
  AnalyticsThreshold,
  AssessmentFigures,
  CampusFigures,
  MonthPoint,
  SavedReport,
} from '../api/types';
import { useApiSession } from '../app/session';
import { useApiResource } from '../app/useApiResource';
import { Button } from '../components/Button';
import { Field } from '../components/Field';

const pct = (p: number | null) => (p === null ? 'no data' : `${p}%`);
const message = (e: unknown) => (e instanceof ApiError ? e.detail : 'Something went wrong. Try again.');
const METRICS: [AnalyticsThreshold['metric'], string][] = [
  ['ATTENDANCE_PERCENT', 'Attendance (school and each class)'],
  ['FEES_COLLECTED_PERCENT', 'Fees collected'],
  ['STAFF_ATTENDANCE_PERCENT', 'Staff attendance'],
];

/** One quoted CSV cell; cells that start like a formula get a leading quote so a spreadsheet will not run them. */
export function csvCell(v: string | number | null): string {
  const s = v === null ? '' : String(v);
  const safe = /^[=+\-@]/.test(s) && Number.isNaN(Number(s)) ? `'${s}` : s;
  return `"${safe.replaceAll('"', '""')}"`;
}

export function overviewCsv(d: AnalyticsOverview): string {
  const rows: (string | number | null)[][] = [
    ['Section', 'Item', 'Value'],
    ['Enrolment', 'Enrolled', d.enrolment.enrolled],
    ['Enrolment', 'Withdrawn', d.enrolment.withdrawn],
    ['Enrolment', 'Transferred out', d.enrolment.transferredOut],
    ['Enrolment', 'Completed', d.enrolment.completed],
    ['Attendance', 'Percent present or late', d.attendance.percent],
    ...d.attendance.sections.map((s) => ['Attendance by class', s.section, s.percent]),
    ...d.attendance.days.map((x) => ['Attendance by day', x.date, x.percent]),
    ['Fees', 'Billed (paise)', d.fees.billedPaise],
    ['Fees', 'Collected (paise)', d.fees.collectedPaise],
    ['Fees', 'Outstanding (paise)', d.fees.outstandingPaise],
  ];
  return rows.map((r) => r.map(csvCell).join(',')).join('\r\n');
}

export function ExportButton({ d }: { d: AnalyticsOverview }) {
  function save() {
    const blob = new Blob([overviewCsv(d)], { type: 'text/csv' });
    const url = URL.createObjectURL(blob);
    const link = document.createElement('a');
    link.href = url;
    link.download = `insights-${d.attendance.from}-to-${d.attendance.to}.csv`;
    link.click();
    URL.revokeObjectURL(url);
  }
  return (
    <p>
      <Button variant="quiet" onClick={save}>
        Download these figures (CSV)
      </Button>
    </p>
  );
}

export function InsightsExtras({
  yearId,
  campusId,
  days,
  onUseRange,
}: {
  yearId: string;
  campusId: string | null;
  days: number;
  onUseRange: (days: number) => void;
}) {
  const [assess] = useApiResource<AssessmentFigures>(
    `/api/v1/academic-years/${yearId}/analytics/assessments`,
  );
  const [trend] = useApiResource<MonthPoint[]>(`/api/v1/academic-years/${yearId}/analytics/trend`);
  const [campuses] = useApiResource<CampusFigures[]>('/api/v1/analytics/campuses');
  const [alerts, reloadAlerts] = useApiResource<AnalyticsAlert[]>(
    `/api/v1/academic-years/${yearId}/analytics/alerts`,
  );
  const a = assess.status === 'ready' && Array.isArray(assess.data.classes) ? assess.data : null;
  const t = trend.status === 'ready' && Array.isArray(trend.data) ? trend.data : [];
  const c = campuses.status === 'ready' && Array.isArray(campuses.data) ? campuses.data : [];
  const al = alerts.status === 'ready' && Array.isArray(alerts.data) ? alerts.data : [];
  return (
    <>
      {al.length > 0 && (
        <section aria-labelledby="alerts-h">
          <h2 id="alerts-h">Below your thresholds</h2>
          <ul className="plain-list">
            {al.map((x) => (
              <li key={x.what}>
                {x.what}: <strong>{pct(x.actualPercent)}</strong>, you asked to be told below {x.minPercent}%.
              </li>
            ))}
          </ul>
        </section>
      )}
      {a && (
        <section aria-labelledby="assess-h">
          <h2 id="assess-h">Assessments</h2>
          {a.classes.length === 0 && a.subjects.length === 0 && a.terms.length === 0 ? (
            <p className="muted">
              No locked assessments to show yet.
              {a.hiddenSmallClasses > 0 &&
                ` ${a.hiddenSmallClasses} classes with fewer than five children are not listed.`}
            </p>
          ) : (
            <>
              <p className="muted">Average marks as a percent of the maximum, locked assessments only.</p>
              {a.terms.length > 0 && (
                <ul className="plain-list" aria-label="Assessment average by term">
                  {a.terms.map((x) => (
                    <li key={x.term}>
                      {x.term}: {pct(x.averagePercent)}
                    </li>
                  ))}
                </ul>
              )}
              {a.subjects.length > 0 && (
                <ul className="plain-list" aria-label="Assessment average by subject">
                  {a.subjects.map((x) => (
                    <li key={x.subject}>
                      {x.subject}: {pct(x.averagePercent)}
                    </li>
                  ))}
                </ul>
              )}
              {a.classes.length > 0 && (
                <ul className="plain-list" aria-label="Assessment average by class">
                  {a.classes.map((x) => (
                    <li key={x.section}>
                      {x.section}: {pct(x.averagePercent)}
                    </li>
                  ))}
                </ul>
              )}
              {a.hiddenSmallClasses > 0 && (
                <p className="muted">
                  {a.hiddenSmallClasses} classes with fewer than five children are not listed.
                </p>
              )}
            </>
          )}
        </section>
      )}
      {t.length > 1 && (
        <section aria-labelledby="trend-h">
          <h2 id="trend-h">Attendance by month</h2>
          <ul className="plain-list" aria-label="Attendance by month">
            {t.map((m) => (
              <li key={m.month}>
                {m.month}: {pct(m.percent)} ({m.attended} of {m.marks})
              </li>
            ))}
          </ul>
        </section>
      )}
      {c.length > 1 && (
        <section aria-labelledby="cmp-h">
          <h2 id="cmp-h">Campuses side by side</h2>
          <table>
            <caption>Last 30 days of attendance and this year&apos;s fees</caption>
            <thead>
              <tr>
                <th scope="col">Campus</th>
                <th scope="col">Enrolled</th>
                <th scope="col">Attendance</th>
                <th scope="col">Fees collected</th>
              </tr>
            </thead>
            <tbody>
              {c.map((x) => (
                <tr key={x.campusId}>
                  <th scope="row">{x.campus}</th>
                  <td>{x.enrolled}</td>
                  <td>{pct(x.attendancePercent)}</td>
                  <td>{pct(x.feesCollectedPercent)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </section>
      )}
      {campusId && <SavedViews campusId={campusId} days={days} onUseRange={onUseRange} />}
      {campusId && <Thresholds campusId={campusId} onChanged={reloadAlerts} />}
    </>
  );
}

function SavedViews({
  campusId,
  days,
  onUseRange,
}: {
  campusId: string;
  days: number;
  onUseRange: (d: number) => void;
}) {
  const session = useApiSession();
  const path = `/api/v1/campuses/${campusId}/analytics/saved-reports`;
  const [list, reload] = useApiResource<SavedReport[]>(path);
  const [name, setName] = useState('');
  const [error, setError] = useState<string | null>(null);
  async function act(fn: () => Promise<unknown>) {
    setError(null);
    try {
      await fn();
      reload();
    } catch (e) {
      setError(message(e));
    }
  }
  const items = list.status === 'ready' && Array.isArray(list.data) ? list.data : [];
  return (
    <section aria-labelledby="views-h">
      <h2 id="views-h">Saved views</h2>
      {error && <p role="alert">{error}</p>}
      <ul className="plain-list">
        {items.map((r) => (
          <li key={r.id}>
            {r.name}, last {r.rangeDays} days{' '}
            <Button variant="quiet" onClick={() => onUseRange(r.rangeDays)}>
              {`Open ${r.name}`}
            </Button>{' '}
            <Button
              variant="quiet"
              onClick={() =>
                void act(() =>
                  apiRequest(session, `/api/v1/analytics/saved-reports/${r.id}`, { method: 'DELETE' }),
                )
              }
            >
              {`Delete ${r.name}`}
            </Button>
          </li>
        ))}
      </ul>
      <div className="form form--inline">
        <Field label="Name for this view" hint={`Keeps the range of ${days} days.`}>
          {(p) => <input {...p} value={name} maxLength={60} onChange={(e) => setName(e.target.value)} />}
        </Field>
        <Button
          variant="quiet"
          disabled={name.trim().length < 2}
          onClick={() =>
            void act(async () => {
              await apiRequest(session, path, {
                method: 'POST',
                body: { name: name.trim(), rangeDays: days },
              });
              setName('');
            })
          }
        >
          Save this view
        </Button>
      </div>
    </section>
  );
}

function Thresholds({ campusId, onChanged }: { campusId: string; onChanged: () => void }) {
  const session = useApiSession();
  const path = `/api/v1/campuses/${campusId}/analytics/thresholds`;
  const [list, reload] = useApiResource<AnalyticsThreshold[]>(path);
  const [error, setError] = useState<string | null>(null);
  const [draft, setDraft] = useState<Record<string, string>>({});
  const items = list.status === 'ready' && Array.isArray(list.data) ? list.data : [];
  async function save(metric: string, value: string | null) {
    setError(null);
    try {
      if (value === null) await apiRequest(session, `${path}/${metric}`, { method: 'DELETE' });
      else
        await apiRequest(session, `${path}/${metric}`, {
          method: 'PUT',
          body: { minPercent: Number(value) },
        });
      reload();
      onChanged();
    } catch (e) {
      setError(message(e));
    }
  }
  return (
    <section aria-labelledby="thr-h">
      <h2 id="thr-h">Tell me when a figure drops</h2>
      <p className="muted">
        A figure below its limit is listed at the top of this page. Nothing is sent to anyone.
      </p>
      {error && <p role="alert">{error}</p>}
      {METRICS.map(([metric, label]) => {
        const current = items.find((i) => i.metric === metric);
        const value = draft[metric] ?? (current ? String(current.minPercent) : '');
        const valid = /^\d+$/.test(value) && Number(value) >= 1 && Number(value) <= 100;
        return (
          <div className="form form--inline" key={metric} role="group" aria-label={label}>
            <Field label={`${label}, lowest percent`}>
              {(p) => (
                <input
                  {...p}
                  inputMode="numeric"
                  value={value}
                  onChange={(e) => setDraft({ ...draft, [metric]: e.target.value })}
                />
              )}
            </Field>
            <Button variant="quiet" disabled={!valid} onClick={() => void save(metric, value)}>
              {`Save limit for ${label}`}
            </Button>
            {current && (
              <Button variant="quiet" onClick={() => void save(metric, null)}>
                {`Remove limit for ${label}`}
              </Button>
            )}
          </div>
        );
      })}
    </section>
  );
}
