import { useState, type FormEvent } from 'react';
import { ApiError, apiRequest } from '../api/client';
import { useApiSession } from '../app/session';
import { useApiResource } from '../app/useApiResource';
import { Button } from '../components/Button';
import { Field } from '../components/Field';
import { ErrorState, LoadingState } from '../components/States';
import { StatusBadge } from '../components/StatusBadge';
import { formatDay } from '../lib/format';

interface Screening {
  id: string;
  kind: 'VISION' | 'HEARING' | 'DENTAL' | 'GROWTH' | 'OTHER';
  result: 'NORMAL' | 'FOLLOW_UP';
  findings: string | null;
  screenedOn: string;
  recordedBy: string;
  voided: boolean;
  voidReason: string | null;
}

const KINDS: Record<Screening['kind'], string> = {
  VISION: 'Vision',
  HEARING: 'Hearing',
  DENTAL: 'Dental',
  GROWTH: 'Height and weight',
  OTHER: 'Other',
};
const oops = (e: unknown) => (e instanceof ApiError ? e.detail : 'Something went wrong.');

/** A child's health screenings for the nurse. Wrong entries are voided with a reason, never changed. */
export function Screenings({ studentId }: { studentId: string }) {
  const session = useApiSession();
  const base = `/api/v1/students/${studentId}/screenings`;
  const [list, reload] = useApiResource<Screening[]>(base);
  const [kind, setKind] = useState('VISION');
  const [result, setResult] = useState('NORMAL');
  const [findings, setFindings] = useState('');
  const [on, setOn] = useState('');
  const [voiding, setVoiding] = useState<string | null>(null);
  const [reason, setReason] = useState('');
  const [problem, setProblem] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  async function run(work: () => Promise<unknown>) {
    setBusy(true);
    setProblem(null);
    try {
      await work();
      reload();
      return true;
    } catch (x) {
      setProblem(oops(x));
      return false;
    } finally {
      setBusy(false);
    }
  }

  async function add(e: FormEvent) {
    e.preventDefault();
    if (on === '') return setProblem('Enter the date of the screening.');
    if (result === 'FOLLOW_UP' && findings.trim().length < 2)
      return setProblem('Say what was found when a child needs follow-up.');
    const ok = await run(() =>
      apiRequest(session, base, {
        method: 'POST',
        body: { kind, result, findings: findings.trim() || undefined, screenedOn: on },
      }),
    );
    if (ok) {
      setFindings('');
      setOn('');
      setResult('NORMAL');
    }
  }

  async function voidIt(e: FormEvent) {
    e.preventDefault();
    if (reason.trim().length < 10) return setProblem('Give a reason of at least 10 characters.');
    const ok = await run(() =>
      apiRequest(session, `${base}/${voiding}/void`, { method: 'POST', body: { reason: reason.trim() } }),
    );
    if (ok) {
      setVoiding(null);
      setReason('');
    }
  }

  return (
    <section aria-labelledby={`scr-h-${studentId}`}>
      <h4 id={`scr-h-${studentId}`}>Screenings</h4>
      {list.status === 'loading' && <LoadingState label="Loading screenings" />}
      {list.status === 'error' && <ErrorState error={list.error} onRetry={reload} />}
      {list.status === 'ready' && list.data.length === 0 && <p className="muted">No screenings recorded.</p>}
      {list.status === 'ready' && list.data.length > 0 && (
        <ul className="plain-list" aria-label="Screenings">
          {list.data.map((s) => (
            <li key={s.id}>
              <p>
                <strong>{KINDS[s.kind]}</strong> · {formatDay(s.screenedOn)}{' '}
                {s.result === 'FOLLOW_UP' && <StatusBadge tone="warning">Needs follow-up</StatusBadge>}{' '}
                {s.voided && <StatusBadge tone="warning">Voided</StatusBadge>}
              </p>
              {s.findings && <p>{s.findings}</p>}
              <p className="muted">
                {s.recordedBy}
                {s.voided && s.voidReason ? `. Voided because: ${s.voidReason}` : ''}
              </p>
              {!s.voided && (
                <Button
                  variant="quiet"
                  aria-label={`Void ${KINDS[s.kind]} screening ${formatDay(s.screenedOn)}`}
                  onClick={() => {
                    setVoiding(s.id);
                    setReason('');
                  }}
                >
                  Void
                </Button>
              )}
            </li>
          ))}
        </ul>
      )}
      {problem && <p role="alert">{problem}</p>}
      {voiding && (
        <form className="form" onSubmit={voidIt} noValidate aria-label="Void a screening">
          <Field label="Why is this screening wrong?" hint="Kept with the record." required>
            {(p) => (
              <input {...p} value={reason} maxLength={300} onChange={(e) => setReason(e.target.value)} />
            )}
          </Field>
          <div className="form__actions">
            <Button type="submit" variant="primary" busy={busy}>
              Void screening
            </Button>
            <Button variant="secondary" onClick={() => setVoiding(null)}>
              Cancel
            </Button>
          </div>
        </form>
      )}
      <form className="form" onSubmit={add} noValidate aria-label="Add a screening">
        <Field label="Kind of screening" required>
          {(p) => (
            <select {...p} value={kind} onChange={(e) => setKind(e.target.value)}>
              {Object.entries(KINDS).map(([k, v]) => (
                <option key={k} value={k}>
                  {v}
                </option>
              ))}
            </select>
          )}
        </Field>
        <Field label="Result" required>
          {(p) => (
            <select {...p} value={result} onChange={(e) => setResult(e.target.value)}>
              <option value="NORMAL">Normal</option>
              <option value="FOLLOW_UP">Needs follow-up</option>
            </select>
          )}
        </Field>
        <Field label="What was found">
          {(p) => (
            <input {...p} value={findings} maxLength={500} onChange={(e) => setFindings(e.target.value)} />
          )}
        </Field>
        <Field label="Date of screening" required>
          {(p) => <input {...p} type="date" value={on} onChange={(e) => setOn(e.target.value)} />}
        </Field>
        <div className="form__actions">
          <Button type="submit" variant="primary" busy={busy}>
            Add screening
          </Button>
        </div>
      </form>
    </section>
  );
}
