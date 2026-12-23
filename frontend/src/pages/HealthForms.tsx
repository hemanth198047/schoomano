import { useState, type FormEvent } from 'react';
import { ApiError, apiRequest } from '../api/client';
import type { Me } from '../api/types';
import { useApiSession } from '../app/session';
import { useApiResource } from '../app/useApiResource';
import { Button } from '../components/Button';
import { Field } from '../components/Field';
import { EmptyState, ErrorState, LoadingState } from '../components/States';
import { StatusBadge } from '../components/StatusBadge';
import { formatDay } from '../lib/format';

export interface HealthForm {
  id: string;
  studentId: string;
  studentName: string;
  bloodGroup: string | null;
  allergies: string | null;
  conditions: string | null;
  medicines: string | null;
  status: 'PENDING' | 'ACCEPTED' | 'DECLINED';
  submittedAt: string;
  submittedBy: string;
  reviewedBy: string | null;
  reviewedAt: string | null;
  reviewNote: string | null;
}

const BLOOD_GROUPS = ['A+', 'A-', 'B+', 'B-', 'AB+', 'AB-', 'O+', 'O-'];
const STATUS_LABEL = {
  PENDING: 'Waiting for the nurse',
  ACCEPTED: 'Added to the record',
  DECLINED: 'Declined',
} as const;

function Details({ f }: { f: HealthForm }) {
  return (
    <dl className="facts">
      {f.bloodGroup && (
        <>
          <dt>Blood group</dt>
          <dd>{f.bloodGroup}</dd>
        </>
      )}
      {f.allergies && (
        <>
          <dt>Allergies</dt>
          <dd>{f.allergies}</dd>
        </>
      )}
      {f.conditions && (
        <>
          <dt>Conditions</dt>
          <dd>{f.conditions}</dd>
        </>
      )}
      {f.medicines && (
        <>
          <dt>Medicines</dt>
          <dd>{f.medicines}</dd>
        </>
      )}
    </dl>
  );
}

/** M12: a guardian sends health details for their child; the school nurse decides what goes into the record. */
export function GuardianHealthForm({ me }: { me: Me }) {
  const session = useApiSession();
  const kids = me.children.filter((c) => c.capabilities.includes('GIVE_CONSENT'));
  const [chosen, setChosen] = useState(kids[0]?.studentId ?? '');
  const [forms, reload] = useApiResource<HealthForm[]>(
    chosen ? `/api/v1/students/${chosen}/health-forms` : null,
  );
  const [busy, setBusy] = useState(false);
  const [problem, setProblem] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);

  if (kids.length === 0) {
    return (
      <EmptyState title="Nothing to show">
        <p>You cannot send health details for any child. Ask the school office.</p>
      </EmptyState>
    );
  }

  async function send(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    const form = e.currentTarget;
    const data = new FormData(form);
    const text = (k: string) => String(data.get(k) ?? '').trim();
    setBusy(true);
    setProblem(null);
    setNotice(null);
    try {
      await apiRequest(session, `/api/v1/students/${chosen}/health-forms`, {
        method: 'POST',
        body: {
          bloodGroup: text('bloodGroup') || undefined,
          allergies: text('allergies') || undefined,
          conditions: text('conditions') || undefined,
          medicines: text('medicines') || undefined,
        },
      });
      form.reset();
      setNotice('Sent. The school nurse will look at it.');
      reload();
    } catch (err) {
      setProblem(err instanceof ApiError ? err.detail : 'The form could not be sent.');
    } finally {
      setBusy(false);
    }
  }

  return (
    <section aria-label="Health details for your child">
      <h2>Send health details</h2>
      <p className="muted">
        Tell the school about allergies, conditions or regular medicines. The school nurse checks what you
        send before it is added to the record.
      </p>
      {kids.length > 1 && (
        <Field label="Child">
          {(p) => (
            <select {...p} value={chosen} onChange={(e) => setChosen(e.target.value)}>
              {kids.map((k) => (
                <option key={k.studentId} value={k.studentId}>
                  {k.displayName}
                </option>
              ))}
            </select>
          )}
        </Field>
      )}
      {problem && <p role="alert">{problem}</p>}
      {notice && <p role="status">{notice}</p>}
      <form className="form" onSubmit={send} aria-label="Health form">
        <Field label="Blood group">
          {(p) => (
            <select {...p} name="bloodGroup" defaultValue="">
              <option value="">Not sure</option>
              {BLOOD_GROUPS.map((b) => (
                <option key={b} value={b}>
                  {b}
                </option>
              ))}
            </select>
          )}
        </Field>
        <Field label="Allergies">
          {(p) => <textarea {...p} name="allergies" rows={2} maxLength={2000} />}
        </Field>
        <Field label="Conditions">
          {(p) => <textarea {...p} name="conditions" rows={2} maxLength={2000} />}
        </Field>
        <Field label="Regular medicines">
          {(p) => <textarea {...p} name="medicines" rows={2} maxLength={2000} />}
        </Field>
        <Button type="submit" variant="primary" busy={busy}>
          Send to the nurse
        </Button>
      </form>
      <h3>Sent so far</h3>
      {forms.status === 'loading' && <LoadingState label="Loading" />}
      {forms.status === 'error' && <ErrorState error={forms.error} />}
      {forms.status === 'ready' && forms.data.length === 0 && <p className="muted">Nothing sent yet.</p>}
      {forms.status === 'ready' && forms.data.length > 0 && (
        <ul className="plain-list">
          {forms.data.map((f) => (
            <li key={f.id}>
              <strong>{formatDay(f.submittedAt.slice(0, 10))}</strong>{' '}
              <StatusBadge
                tone={f.status === 'ACCEPTED' ? 'success' : f.status === 'DECLINED' ? 'danger' : 'neutral'}
              >
                {STATUS_LABEL[f.status]}
              </StatusBadge>
              <Details f={f} />
              {f.reviewNote && <p className="muted">{`Nurse’s note: ${f.reviewNote}`}</p>}
            </li>
          ))}
        </ul>
      )}
    </section>
  );
}

/** The nurse's queue of forms from guardians. */
export function NurseHealthForms({ yearId }: { yearId: string }) {
  const session = useApiSession();
  const [forms, reload] = useApiResource<HealthForm[]>(`/api/v1/academic-years/${yearId}/health-forms`);
  const [busy, setBusy] = useState(false);
  const [problem, setProblem] = useState<string | null>(null);
  const [declining, setDeclining] = useState<string | null>(null);
  const [reason, setReason] = useState('');

  async function act(path: string, body?: unknown) {
    setBusy(true);
    setProblem(null);
    try {
      await apiRequest(session, path, { method: 'POST', body });
      setDeclining(null);
      setReason('');
      reload();
    } catch (err) {
      setProblem(err instanceof ApiError ? err.detail : 'That did not work.');
    } finally {
      setBusy(false);
    }
  }

  return (
    <section aria-labelledby="forms-h">
      <h2 id="forms-h">Forms from guardians</h2>
      {problem && <p role="alert">{problem}</p>}
      {forms.status === 'loading' && <LoadingState label="Loading forms" />}
      {forms.status === 'error' && <ErrorState error={forms.error} />}
      {forms.status === 'ready' && forms.data.length === 0 && <p className="muted">No forms are waiting.</p>}
      {forms.status === 'ready' && (
        <ul className="plain-list">
          {forms.data.map((f) => (
            <li key={f.id}>
              <strong>{f.studentName}</strong>
              <span className="muted">{` · from ${f.submittedBy}, ${formatDay(f.submittedAt.slice(0, 10))}`}</span>
              <Details f={f} />
              {declining === f.id ? (
                <div className="form">
                  <Field label="Reason for declining" required>
                    {(p) => (
                      <textarea {...p} rows={2} value={reason} onChange={(e) => setReason(e.target.value)} />
                    )}
                  </Field>
                  <Button
                    busy={busy}
                    disabled={reason.trim().length < 5}
                    onClick={() =>
                      void act(`/api/v1/health-forms/${f.id}/decline`, { reason: reason.trim() })
                    }
                  >
                    Decline form
                  </Button>{' '}
                  <Button variant="quiet" onClick={() => setDeclining(null)}>
                    Cancel
                  </Button>
                </div>
              ) : (
                <p className="form__actions">
                  <Button
                    variant="primary"
                    busy={busy}
                    aria-label={`Add to the record for ${f.studentName}`}
                    onClick={() => void act(`/api/v1/health-forms/${f.id}/accept`)}
                  >
                    Add to record
                  </Button>{' '}
                  <Button
                    variant="quiet"
                    aria-label={`Decline the form for ${f.studentName}`}
                    onClick={() => setDeclining(f.id)}
                  >
                    Decline
                  </Button>
                </p>
              )}
            </li>
          ))}
        </ul>
      )}
    </section>
  );
}
