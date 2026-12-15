import { useState, type FormEvent } from 'react';
import { ApiError, apiRequest } from '../api/client';
import { useApiSession } from '../app/session';
import { useApiResource } from '../app/useApiResource';
import { Button } from '../components/Button';
import { Field } from '../components/Field';
import { ErrorState, LoadingState } from '../components/States';
import { StatusBadge } from '../components/StatusBadge';
import { formatDay } from '../lib/format';

interface Dose {
  id: string;
  givenAt: string;
  outcome: 'GIVEN' | 'REFUSED' | 'MISSED';
  note: string | null;
  recordedBy: string;
}
interface Medication {
  id: string;
  medicine: string;
  dose: string;
  schedule: string;
  startOn: string;
  endOn: string | null;
  consentNote: string;
  status: 'ACTIVE' | 'STOPPED';
  recordedBy: string;
  stopReason: string | null;
  doses: Dose[];
}

const OUTCOMES: Record<Dose['outcome'], string> = { GIVEN: 'Given', REFUSED: 'Refused', MISSED: 'Missed' };
const oops = (e: unknown) => (e instanceof ApiError ? e.detail : 'Something went wrong.');

/** Medicines a child takes at school, with the family's consent noted, each dose recorded, and stopping with a reason. */
export function Medications({ studentId }: { studentId: string }) {
  const session = useApiSession();
  const base = `/api/v1/students/${studentId}/medications`;
  const [list, reload] = useApiResource<Medication[]>(base);
  const [medicine, setMedicine] = useState('');
  const [dose, setDose] = useState('');
  const [schedule, setSchedule] = useState('');
  const [startOn, setStartOn] = useState('');
  const [endOn, setEndOn] = useState('');
  const [consent, setConsent] = useState('');
  const [stopping, setStopping] = useState<string | null>(null);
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
    if (medicine.trim().length < 2 || dose.trim() === '' || schedule.trim().length < 2 || startOn === '')
      return setProblem('Enter the medicine, dose, when it is given and the start date.');
    if (consent.trim().length < 5) return setProblem("Note how the family's consent was given.");
    const ok = await run(() =>
      apiRequest(session, base, {
        method: 'POST',
        body: {
          medicine: medicine.trim(),
          dose: dose.trim(),
          schedule: schedule.trim(),
          startOn,
          endOn: endOn || undefined,
          consentNote: consent.trim(),
        },
      }),
    );
    if (ok) {
      setMedicine('');
      setDose('');
      setSchedule('');
      setStartOn('');
      setEndOn('');
      setConsent('');
    }
  }

  async function stop(e: FormEvent) {
    e.preventDefault();
    if (reason.trim().length < 5) return setProblem('Give a reason of at least 5 characters.');
    const ok = await run(() =>
      apiRequest(session, `/api/v1/medications/${stopping}/stop`, {
        method: 'POST',
        body: { reason: reason.trim() },
      }),
    );
    if (ok) {
      setStopping(null);
      setReason('');
    }
  }

  return (
    <section aria-labelledby={`med-h-${studentId}`}>
      <h4 id={`med-h-${studentId}`}>Medication at school</h4>
      {list.status === 'loading' && <LoadingState label="Loading medication" />}
      {list.status === 'error' && <ErrorState error={list.error} onRetry={reload} />}
      {list.status === 'ready' && list.data.length === 0 && <p className="muted">No medication recorded.</p>}
      {list.status === 'ready' && list.data.length > 0 && (
        <ul className="plain-list" aria-label="Medication">
          {list.data.map((m) => (
            <li key={m.id}>
              <p>
                <strong>{m.medicine}</strong>, {m.dose}: {m.schedule}{' '}
                {m.status === 'STOPPED' && <StatusBadge tone="warning">Stopped</StatusBadge>}
              </p>
              <p className="muted">
                From {formatDay(m.startOn)}
                {m.endOn ? ` to ${formatDay(m.endOn)}` : ''}. Consent: {m.consentNote}.
                {m.stopReason ? ` Stopped because: ${m.stopReason}` : ''}
              </p>
              {m.doses.length > 0 && (
                <ul className="plain-list" aria-label={`Doses of ${m.medicine}`}>
                  {m.doses.slice(0, 5).map((d) => (
                    <li key={d.id}>
                      {OUTCOMES[d.outcome]}{' '}
                      {new Date(d.givenAt).toLocaleString('en-IN', {
                        dateStyle: 'medium',
                        timeStyle: 'short',
                      })}
                      {d.note ? `: ${d.note}` : ''} <span className="muted">({d.recordedBy})</span>
                    </li>
                  ))}
                </ul>
              )}
              {m.status === 'ACTIVE' && (
                <div className="form__actions">
                  {(['GIVEN', 'REFUSED', 'MISSED'] as const).map((o) => (
                    <Button
                      key={o}
                      variant="quiet"
                      busy={busy}
                      onClick={() =>
                        void run(() =>
                          apiRequest(session, `/api/v1/medications/${m.id}/doses`, {
                            method: 'POST',
                            body: { outcome: o },
                          }),
                        )
                      }
                    >{`${OUTCOMES[o]}: ${m.medicine}`}</Button>
                  ))}
                  <Button
                    variant="quiet"
                    onClick={() => {
                      setStopping(m.id);
                      setReason('');
                    }}
                  >{`Stop ${m.medicine}`}</Button>
                </div>
              )}
            </li>
          ))}
        </ul>
      )}
      {problem && <p role="alert">{problem}</p>}
      {stopping && (
        <form className="form" onSubmit={stop} noValidate aria-label="Stop a medication">
          <Field label="Why is it stopped?" required>
            {(p) => (
              <input {...p} value={reason} maxLength={300} onChange={(e) => setReason(e.target.value)} />
            )}
          </Field>
          <div className="form__actions">
            <Button type="submit" variant="primary" busy={busy}>
              Stop medication
            </Button>
            <Button variant="secondary" onClick={() => setStopping(null)}>
              Cancel
            </Button>
          </div>
        </form>
      )}
      <form className="form" onSubmit={add} noValidate aria-label="Add a medication">
        <Field label="Medicine" required>
          {(p) => (
            <input {...p} value={medicine} maxLength={80} onChange={(e) => setMedicine(e.target.value)} />
          )}
        </Field>
        <Field label="Dose" required>
          {(p) => <input {...p} value={dose} maxLength={60} onChange={(e) => setDose(e.target.value)} />}
        </Field>
        <Field label="When it is given" required>
          {(p) => (
            <input {...p} value={schedule} maxLength={200} onChange={(e) => setSchedule(e.target.value)} />
          )}
        </Field>
        <Field label="Starts on" required>
          {(p) => <input {...p} type="date" value={startOn} onChange={(e) => setStartOn(e.target.value)} />}
        </Field>
        <Field label="Ends on">
          {(p) => <input {...p} type="date" value={endOn} onChange={(e) => setEndOn(e.target.value)} />}
        </Field>
        <Field label="How the family consented" required>
          {(p) => (
            <input {...p} value={consent} maxLength={300} onChange={(e) => setConsent(e.target.value)} />
          )}
        </Field>
        <div className="form__actions">
          <Button type="submit" variant="primary" busy={busy}>
            Add medication
          </Button>
        </div>
      </form>
    </section>
  );
}
