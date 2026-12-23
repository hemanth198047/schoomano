import { useState } from 'react';
import { ApiError, apiRequest } from '../api/client';
import type { LongStay, RegisterVisit, VisitHost } from '../api/types';
import { useApiSession } from '../app/session';
import { useApiResource } from '../app/useApiResource';
import { Button } from '../components/Button';
import { Field } from '../components/Field';
import { formatDateTime } from '../lib/format';
import { csvCell } from './InsightsExtras';

const message = (e: unknown) => (e instanceof ApiError ? e.detail : 'Something went wrong. Try again.');

export function registerCsv(rows: RegisterVisit[]): string {
  const head = ['Visitor', 'Organisation', 'Purpose', 'Host', 'In', 'Out', 'ID checked'];
  const lines = rows.map((v) => [
    v.visitorName,
    v.organisation,
    v.purpose,
    v.host,
    v.checkedInAt,
    v.checkedOutAt,
    v.idChecked,
  ]);
  return [head, ...lines].map((r) => r.map(csvCell).join(',')).join('\r\n');
}

/** M21: book a group in together (one name per line), and see who has stayed long with a button to remind their hosts. */
export function VisitorGroup({ campusId, onChanged }: { campusId: string; onChanged: () => void }) {
  const session = useApiSession();
  const [hosts] = useApiResource<VisitHost[]>(`/api/v1/campuses/${campusId}/visit-hosts`);
  const [long, reloadLong] = useApiResource<LongStay[]>(
    `/api/v1/campuses/${campusId}/visits/long-stay?hours=3`,
  );
  const [names, setNames] = useState('');
  const [org, setOrg] = useState('');
  const [purpose, setPurpose] = useState('');
  const [host, setHost] = useState('');
  const [from, setFrom] = useState('');
  const [to, setTo] = useState('');
  const [note, setNote] = useState<string | null>(null);
  const [problem, setProblem] = useState<string | null>(null);
  const guests = names
    .split('\n')
    .map((n) => n.trim())
    .filter(Boolean);

  async function save() {
    setProblem(null);
    setNote(null);
    try {
      await apiRequest(session, `/api/v1/campuses/${campusId}/visits/group`, {
        method: 'POST',
        body: {
          guests: guests.map((name) => ({ name })),
          organisation: org.trim() || null,
          purpose: purpose.trim(),
          hostPersonId: host || null,
        },
      });
      setNote(`${guests.length} visitors checked in.`);
      setNames('');
      onChanged();
      reloadLong();
    } catch (e) {
      setProblem(message(e));
    }
  }

  async function remind() {
    setProblem(null);
    try {
      const r = await apiRequest<{ hosts: number; visitors: number }>(
        session,
        `/api/v1/campuses/${campusId}/visits/remind-hosts?hours=3`,
        { method: 'POST', body: {} },
      );
      setNote(`Reminded ${r.hosts} hosts about ${r.visitors} visitors.`);
    } catch (e) {
      setProblem(message(e));
    }
  }

  async function download() {
    setProblem(null);
    try {
      const rows = await apiRequest<RegisterVisit[]>(
        session,
        `/api/v1/campuses/${campusId}/visits/register?from=${from}&to=${to}`,
      );
      const url = URL.createObjectURL(new Blob([registerCsv(rows)], { type: 'text/csv' }));
      const link = document.createElement('a');
      link.href = url;
      link.download = `visitor-register-${from}-to-${to}.csv`;
      link.click();
      URL.revokeObjectURL(url);
      setNote(`${rows.length} visits downloaded.`);
    } catch (e) {
      setProblem(message(e));
    }
  }

  return (
    <section aria-labelledby="group-h">
      <h2 id="group-h">Groups and long stays</h2>
      <div className="form">
        <Field label="Group members" hint="One name per line, up to 25. Use the single form for badges.">
          {(p) => <textarea {...p} rows={4} value={names} onChange={(e) => setNames(e.target.value)} />}
        </Field>
        <Field label="Group organisation">
          {(p) => <input {...p} value={org} onChange={(e) => setOrg(e.target.value)} />}
        </Field>
        <Field label="Group purpose">
          {(p) => <input {...p} value={purpose} onChange={(e) => setPurpose(e.target.value)} />}
        </Field>
        <Field label="Group host">
          {(p) => (
            <select {...p} value={host} onChange={(e) => setHost(e.target.value)}>
              <option value="">No host</option>
              {(hosts.status === 'ready' ? hosts.data : []).map((h) => (
                <option key={h.personId} value={h.personId}>
                  {h.name}, {h.designation}
                </option>
              ))}
            </select>
          )}
        </Field>
        <Button
          disabled={guests.length === 0 || guests.length > 25 || purpose.trim().length < 2}
          onClick={() => void save()}
        >
          Check the group in
        </Button>
      </div>
      {long.status === 'ready' && long.data.length > 0 && (
        <>
          <h3>Inside three hours or more</h3>
          <ul className="plain-list">
            {long.data.map((v) => (
              <li key={v.id}>
                <strong>{v.visitorName}</strong>{' '}
                <span className="muted">
                  since {formatDateTime(v.checkedInAt)}, {Math.floor(v.minutesInside / 60)} h{' '}
                  {v.minutesInside % 60} min
                  {v.host ? `, host ${v.host}` : ', no host'}
                </span>
              </li>
            ))}
          </ul>
          <Button variant="secondary" onClick={() => void remind()}>
            Remind their hosts
          </Button>
        </>
      )}
      <h3>Visitor register</h3>
      <div className="form form--inline">
        <Field label="Register from">
          {(p) => <input {...p} type="date" value={from} onChange={(e) => setFrom(e.target.value)} />}
        </Field>
        <Field label="Register to">
          {(p) => <input {...p} type="date" value={to} onChange={(e) => setTo(e.target.value)} />}
        </Field>
        <Button variant="secondary" disabled={!from || !to} onClick={() => void download()}>
          Download the register
        </Button>
      </div>
      {note && <p role="status">{note}</p>}
      {problem && <p role="alert">{problem}</p>}
    </section>
  );
}
