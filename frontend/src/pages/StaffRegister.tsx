import { useState } from 'react';
import { ApiError, apiRequest } from '../api/client';
import { useApiSession } from '../app/session';
import { useApiResource } from '../app/useApiResource';
import { Button } from '../components/Button';
import { Field } from '../components/Field';
import { ErrorState, LoadingState } from '../components/States';

interface Row {
  personId: string;
  name: string;
  designation: string;
  status: Status | null;
  note: string | null;
  approvedLeave: boolean;
}
interface Summary {
  personId: string;
  name: string;
  present: number;
  late: number;
  halfDays: number;
  absent: number;
  onLeave: number;
}
type Status = 'PRESENT' | 'LATE' | 'HALF_DAY' | 'ABSENT' | 'ON_LEAVE';

const LABEL: Record<Status, string> = {
  PRESENT: 'Present',
  LATE: 'Late',
  HALF_DAY: 'Half day',
  ABSENT: 'Absent',
  ON_LEAVE: 'On leave',
};

/** M16: HR's daily register of the campus's staff, and a month's summary. */
export function StaffRegister({ campusId, today }: { campusId: string; today: string }) {
  const session = useApiSession();
  const [date, setDate] = useState(today);
  const [rows, reload] = useApiResource<Row[]>(`/api/v1/campuses/${campusId}/staff-attendance?date=${date}`);
  const [summary, reloadSummary] = useApiResource<Summary[]>(
    `/api/v1/campuses/${campusId}/staff-attendance/summary?month=${date.slice(0, 7)}`,
  );
  const [picked, setPicked] = useState<Record<string, Status>>({});
  const [busy, setBusy] = useState(false);
  const [problem, setProblem] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);

  const chosen = (r: Row): Status | '' =>
    picked[r.personId] ?? r.status ?? (r.approvedLeave ? 'ON_LEAVE' : '');

  async function save() {
    if (rows.status !== 'ready') return;
    const marks = rows.data
      .filter((r) => chosen(r) !== '')
      .map((r) => ({ personId: r.personId, status: chosen(r), note: r.note ?? undefined }));
    setBusy(true);
    setProblem(null);
    setNotice(null);
    try {
      await apiRequest(session, `/api/v1/campuses/${campusId}/staff-attendance`, {
        method: 'PUT',
        body: { date, marks },
      });
      setNotice(`Saved ${marks.length} ${marks.length === 1 ? 'mark' : 'marks'}.`);
      setPicked({});
      reload();
      reloadSummary();
    } catch (err) {
      setProblem(err instanceof ApiError ? err.detail : 'The register could not be saved.');
    } finally {
      setBusy(false);
    }
  }

  return (
    <section aria-labelledby="register-h">
      <h2 id="register-h">Staff attendance</h2>
      <Field label="Day">
        {(p) => (
          <input
            {...p}
            type="date"
            value={date}
            max={today}
            onChange={(e) => {
              setDate(e.target.value);
              setPicked({});
            }}
          />
        )}
      </Field>
      {problem && <p role="alert">{problem}</p>}
      {notice && <p role="status">{notice}</p>}
      {rows.status === 'loading' && <LoadingState label="Loading the register" />}
      {rows.status === 'error' && <ErrorState error={rows.error} onRetry={reload} />}
      {rows.status === 'ready' && (
        <>
          <table className="table">
            <caption className="visually-hidden">{`Staff attendance on ${date}`}</caption>
            <thead>
              <tr>
                <th scope="col">Staff</th>
                <th scope="col">Mark</th>
              </tr>
            </thead>
            <tbody>
              {rows.data.map((r) => (
                <tr key={r.personId}>
                  <th scope="row">
                    {r.name} <span className="muted">{r.designation}</span>
                  </th>
                  <td>
                    <select
                      aria-label={`Mark for ${r.name}`}
                      value={chosen(r)}
                      onChange={(e) => setPicked({ ...picked, [r.personId]: e.target.value as Status })}
                    >
                      <option value="">Not marked</option>
                      {(Object.keys(LABEL) as Status[]).map((s) => (
                        <option key={s} value={s}>
                          {LABEL[s]}
                        </option>
                      ))}
                    </select>
                    {r.approvedLeave && <span className="muted"> approved leave</span>}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
          <Button variant="primary" busy={busy} onClick={() => void save()}>
            Save register
          </Button>
        </>
      )}
      {summary.status === 'ready' && summary.data.length > 0 && (
        <>
          <h3>{`Month so far (${date.slice(0, 7)})`}</h3>
          <ul className="plain-list" aria-label="Month summary">
            {summary.data.map((s) => (
              <li key={s.personId}>
                <strong>{s.name}</strong>: {s.present} present, {s.late} late, {s.halfDays} half days,{' '}
                {s.absent} absent, {s.onLeave} on leave
              </li>
            ))}
          </ul>
        </>
      )}
    </section>
  );
}
