import { useState, type FormEvent } from 'react';
import { ApiError, apiRequest } from '../api/client';
import { useApiSession } from '../app/session';
import { useApiResource } from '../app/useApiResource';
import { Button } from '../components/Button';
import { Field } from '../components/Field';
import { ErrorState, LoadingState } from '../components/States';
import { StatusBadge } from '../components/StatusBadge';
import { formatDay } from '../lib/format';

interface Vaccination {
  id: string;
  vaccine: string;
  dose: string | null;
  givenOn: string;
  batchNumber: string | null;
  note: string | null;
  recordedBy: string;
  voided: boolean;
  voidReason: string | null;
}

const oops = (e: unknown) => (e instanceof ApiError ? e.detail : 'Something went wrong.');

/** A child's vaccination records for the nurse. Wrong entries are voided with a reason, never changed. */
export function Vaccinations({ studentId }: { studentId: string }) {
  const session = useApiSession();
  const base = `/api/v1/students/${studentId}/vaccinations`;
  const [list, reload] = useApiResource<Vaccination[]>(base);
  const [vaccine, setVaccine] = useState('');
  const [dose, setDose] = useState('');
  const [givenOn, setGivenOn] = useState('');
  const [batch, setBatch] = useState('');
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
    if (vaccine.trim().length < 2 || givenOn === '')
      return setProblem('Enter the vaccine and the date it was given.');
    const ok = await run(() =>
      apiRequest(session, base, {
        method: 'POST',
        body: {
          vaccine: vaccine.trim(),
          dose: dose.trim() || undefined,
          givenOn,
          batchNumber: batch.trim() || undefined,
        },
      }),
    );
    if (ok) {
      setVaccine('');
      setDose('');
      setGivenOn('');
      setBatch('');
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
    <section aria-labelledby={`vacc-h-${studentId}`}>
      <h4 id={`vacc-h-${studentId}`}>Vaccinations</h4>
      {list.status === 'loading' && <LoadingState label="Loading vaccinations" />}
      {list.status === 'error' && <ErrorState error={list.error} onRetry={reload} />}
      {list.status === 'ready' && list.data.length === 0 && (
        <p className="muted">No vaccinations recorded.</p>
      )}
      {list.status === 'ready' && list.data.length > 0 && (
        <ul className="plain-list" aria-label="Vaccinations">
          {list.data.map((v) => (
            <li key={v.id}>
              <p>
                <strong>{v.vaccine}</strong>
                {v.dose ? `, ${v.dose}` : ''} · {formatDay(v.givenOn)}
                {v.batchNumber ? ` · batch ${v.batchNumber}` : ''}{' '}
                {v.voided && <StatusBadge tone="warning">Voided</StatusBadge>}
              </p>
              <p className="muted">
                {v.recordedBy}
                {v.voided && v.voidReason ? `. Voided because: ${v.voidReason}` : ''}
              </p>
              {!v.voided && (
                <Button
                  variant="quiet"
                  aria-label={`Void ${v.vaccine} ${formatDay(v.givenOn)}`}
                  onClick={() => {
                    setVoiding(v.id);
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
        <form className="form" onSubmit={voidIt} noValidate>
          <Field label="Why is this record wrong?" hint="Kept with the record." required>
            {(p) => (
              <input {...p} value={reason} maxLength={300} onChange={(e) => setReason(e.target.value)} />
            )}
          </Field>
          <div className="form__actions">
            <Button type="submit" variant="primary" busy={busy}>
              Void record
            </Button>
            <Button variant="secondary" onClick={() => setVoiding(null)}>
              Cancel
            </Button>
          </div>
        </form>
      )}
      <form className="form" onSubmit={add} noValidate aria-label="Add a vaccination">
        <Field label="Vaccine" required>
          {(p) => (
            <input {...p} value={vaccine} maxLength={80} onChange={(e) => setVaccine(e.target.value)} />
          )}
        </Field>
        <Field label="Dose">
          {(p) => <input {...p} value={dose} maxLength={40} onChange={(e) => setDose(e.target.value)} />}
        </Field>
        <Field label="Date given" required>
          {(p) => <input {...p} type="date" value={givenOn} onChange={(e) => setGivenOn(e.target.value)} />}
        </Field>
        <Field label="Batch number">
          {(p) => <input {...p} value={batch} maxLength={40} onChange={(e) => setBatch(e.target.value)} />}
        </Field>
        <div className="form__actions">
          <Button type="submit" variant="primary" busy={busy}>
            Add vaccination
          </Button>
        </div>
      </form>
    </section>
  );
}
