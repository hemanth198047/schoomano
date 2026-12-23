import { useState } from 'react';
import { ApiError, apiRequest } from '../api/client';
import type { PayrollRun, StaffMember } from '../api/types';
import { useApiSession } from '../app/session';
import { useApiResource } from '../app/useApiResource';
import { Button } from '../components/Button';
import { Field } from '../components/Field';
import { ErrorState, LoadingState } from '../components/States';
import { StatusBadge } from '../components/StatusBadge';
import { formatDay, formatPaise } from '../lib/format';

const message = (e: unknown) => (e instanceof ApiError ? e.detail : 'Something went wrong. Try again.');

/** Rupees as typed (blank means none) to whole paise, or null when it is not an amount. */
function toPaise(text: string): number | null {
  const t = text.replace(/[₹,\s]/g, '');
  if (t === '') return 0;
  const m = /^(\d{1,9})(?:\.(\d{1,2}))?$/.exec(t);
  return m ? Number(m[1]) * 100 + Number((m[2] ?? '').padEnd(2, '0') || '0') : null;
}

/** B167: one month's pay for the campus's staff. For HR managers only. */
export function Payroll({
  campusId,
  staff,
  thisMonth,
}: {
  campusId: string;
  staff: StaffMember[];
  thisMonth: string;
}) {
  const session = useApiSession();
  const [month, setMonth] = useState(thisMonth);
  const [run, reload] = useApiResource<PayrollRun>(
    /^\d{4}-\d{2}$/.test(month) ? `/api/v1/campuses/${campusId}/payroll?month=${month}` : null,
  );
  const active = staff.filter((s) => s.status === 'ACTIVE');
  const [person, setPerson] = useState('');
  const [basic, setBasic] = useState('');
  const [allow, setAllow] = useState('');
  const [ded, setDed] = useState('');
  const [note, setNote] = useState('');
  const [error, setError] = useState<string | null>(null);
  const who = person || active[0]?.personId || '';
  const amounts = [toPaise(basic), toPaise(allow), toPaise(ded)];
  const valid =
    who !== '' && basic.trim() !== '' && amounts.every((a) => a !== null) && /^\d{4}-\d{2}$/.test(month);

  async function act(fn: () => Promise<unknown>) {
    setError(null);
    try {
      await fn();
      reload();
    } catch (e) {
      setError(message(e));
    }
  }
  if (staff.length === 0) return null;
  return (
    <section aria-labelledby="payroll-h">
      <h2 id="payroll-h">Payroll</h2>
      <Field label="Month">
        {(p) => <input {...p} type="month" value={month} onChange={(e) => setMonth(e.target.value)} />}
      </Field>
      {run.status === 'loading' && <LoadingState label="Loading payroll" />}
      {run.status === 'error' && <ErrorState error={run.error} onRetry={reload} />}
      {run.status === 'ready' && (
        <>
          <p className="muted">
            {run.data.people} {run.data.people === 1 ? 'record' : 'records'}, {run.data.paid} paid, net total{' '}
            {formatPaise(run.data.netPaise)}.
          </p>
          <ul className="plain-list" aria-label="Payroll records">
            {run.data.entries.map((e) => (
              <li key={e.id}>
                <strong>{e.name}</strong>: basic {formatPaise(e.basicPaise)}, allowances{' '}
                {formatPaise(e.allowancesPaise)}, deductions {formatPaise(e.deductionsPaise)}, net{' '}
                {formatPaise(e.netPaise)}{' '}
                {e.status === 'PAID' ? (
                  <StatusBadge tone="success">{`Paid ${e.paidOn ? formatDay(e.paidOn) : ''}`}</StatusBadge>
                ) : (
                  <>
                    <Button
                      variant="quiet"
                      onClick={() =>
                        void act(() =>
                          apiRequest(session, `/api/v1/payroll/${e.id}/paid`, { method: 'POST' }),
                        )
                      }
                    >
                      {`Mark ${e.name} paid`}
                    </Button>{' '}
                    <Button
                      variant="quiet"
                      onClick={() =>
                        void act(() => apiRequest(session, `/api/v1/payroll/${e.id}`, { method: 'DELETE' }))
                      }
                    >
                      {`Remove ${e.name}'s record`}
                    </Button>
                  </>
                )}
              </li>
            ))}
          </ul>
        </>
      )}
      {error && <p role="alert">{error}</p>}
      <div className="form form--inline" role="group" aria-label="Record pay">
        <Field label="Pay for">
          {(p) => (
            <select {...p} value={who} onChange={(e) => setPerson(e.target.value)}>
              {active.map((s) => (
                <option key={s.personId} value={s.personId}>
                  {s.name}
                </option>
              ))}
            </select>
          )}
        </Field>
        <Field label="Basic pay (₹)">
          {(p) => (
            <input {...p} inputMode="decimal" value={basic} onChange={(e) => setBasic(e.target.value)} />
          )}
        </Field>
        <Field label="Allowances (₹)" hint="Optional">
          {(p) => (
            <input {...p} inputMode="decimal" value={allow} onChange={(e) => setAllow(e.target.value)} />
          )}
        </Field>
        <Field label="Deductions (₹)" hint="Optional">
          {(p) => <input {...p} inputMode="decimal" value={ded} onChange={(e) => setDed(e.target.value)} />}
        </Field>
        <Field label="Note" hint="Optional">
          {(p) => <input {...p} value={note} maxLength={300} onChange={(e) => setNote(e.target.value)} />}
        </Field>
        <Button
          disabled={!valid}
          onClick={() =>
            void act(async () => {
              await apiRequest(session, `/api/v1/campuses/${campusId}/staff/${who}/payroll/${month}`, {
                method: 'PUT',
                body: {
                  basicPaise: amounts[0],
                  allowancesPaise: amounts[1],
                  deductionsPaise: amounts[2],
                  note: note.trim() || undefined,
                },
              });
              setBasic('');
              setAllow('');
              setDed('');
              setNote('');
            })
          }
        >
          Save pay
        </Button>
      </div>
    </section>
  );
}
