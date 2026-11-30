import { useState } from 'react';
import { ApiError, apiRequest } from '../api/client';
import type { StudentListItem, SupportConcern } from '../api/types';
import { useApiSession } from '../app/session';
import { useApiResource } from '../app/useApiResource';
import { Button } from '../components/Button';
import { Field } from '../components/Field';
import { EmptyState, ErrorState, LoadingState } from '../components/States';

const CATEGORIES: Record<string, string> = {
  LEARNING: 'Learning',
  BEHAVIOUR: 'Behaviour',
  WELLBEING: 'Wellbeing',
  ATTENDANCE: 'Attendance',
  FAMILY: 'Family',
  OTHER: 'Other',
};
const message = (e: unknown) => (e instanceof ApiError ? e.detail : 'Something went wrong. Try again.');

/** A teacher tells the school about a worry. They get a receipt only and cannot read the case afterwards. */
export function RaiseConcern({ yearId }: { yearId: string }) {
  const session = useApiSession();
  const [query, setQuery] = useState('');
  const [submitted, setSubmitted] = useState('');
  const [student, setStudent] = useState<StudentListItem | null>(null);
  const [category, setCategory] = useState('WELLBEING');
  const [description, setDescription] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [receipt, setReceipt] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [found] = useApiResource<{ students: StudentListItem[] }>(
    submitted ? `/api/v1/academic-years/${yearId}/students?limit=8&q=${encodeURIComponent(submitted)}` : null,
  );

  async function send() {
    if (!student) return;
    setBusy(true);
    setError(null);
    try {
      await apiRequest(session, `/api/v1/students/${student.id}/support-concerns`, {
        method: 'POST',
        body: { category, description: description.trim() },
      });
      setReceipt(`Your concern about ${student.displayName} has gone to the principal.`);
      setStudent(null);
      setDescription('');
    } catch (e) {
      setError(message(e));
    } finally {
      setBusy(false);
    }
  }

  return (
    <section aria-labelledby="raise-h">
      <h2 id="raise-h">Raise a concern</h2>
      {receipt && <p role="status">{receipt}</p>}
      {!student ? (
        <>
          <div className="form form--inline">
            <Field label="Find the child" hint="Name or school reference">
              {(p) => <input {...p} value={query} onChange={(e) => setQuery(e.target.value)} />}
            </Field>
          </div>
          <p className="form__actions">
            <Button disabled={query.trim().length < 2} onClick={() => setSubmitted(query.trim())}>
              Search
            </Button>
          </p>
          {found.status === 'ready' && (
            <ul className="plain-list">
              {found.data.students.map((s) => (
                <li key={s.id}>
                  {s.displayName} <span className="muted">{s.schoolRef}</span>{' '}
                  <Button variant="quiet" onClick={() => setStudent(s)}>{`Choose ${s.displayName}`}</Button>
                </li>
              ))}
            </ul>
          )}
        </>
      ) : (
        <>
          <p>
            Concern about <strong>{student.displayName}</strong>{' '}
            <Button variant="quiet" onClick={() => setStudent(null)}>
              Choose someone else
            </Button>
          </p>
          <div className="form">
            <Field label="Category">
              {(p) => (
                <select {...p} value={category} onChange={(e) => setCategory(e.target.value)}>
                  {Object.entries(CATEGORIES).map(([k, v]) => (
                    <option key={k} value={k}>
                      {v}
                    </option>
                  ))}
                </select>
              )}
            </Field>
            <Field label="What have you noticed?" hint="10 to 2000 characters">
              {(p) => (
                <textarea
                  {...p}
                  rows={4}
                  value={description}
                  onChange={(e) => setDescription(e.target.value)}
                />
              )}
            </Field>
          </div>
          {error && <p role="alert">{error}</p>}
          <p className="form__actions">
            <Button disabled={busy || description.trim().length < 10} onClick={() => void send()}>
              Send concern
            </Button>
          </p>
        </>
      )}
    </section>
  );
}

/** The principal's list of concerns waiting for a decision: take one on as a case, or decline with a reason. */
export function ConcernInbox({ yearId, onTaken }: { yearId: string; onTaken: (caseId: string) => void }) {
  const session = useApiSession();
  const [list, reload] = useApiResource<SupportConcern[]>(
    `/api/v1/academic-years/${yearId}/support-concerns?status=OPEN`,
  );
  const [declining, setDeclining] = useState<string | null>(null);
  const [note, setNote] = useState('');
  const [error, setError] = useState<string | null>(null);

  async function act(path: string, body: unknown, after?: (r: { id: string }) => void) {
    setError(null);
    try {
      const r = await apiRequest<{ id: string }>(session, path, { method: 'POST', body });
      setDeclining(null);
      setNote('');
      reload();
      after?.(r);
    } catch (e) {
      setError(message(e));
    }
  }

  return (
    <section aria-labelledby="concerns-h">
      <h2 id="concerns-h">Concerns raised</h2>
      {list.status === 'loading' && <LoadingState label="Loading concerns" />}
      {list.status === 'error' && <ErrorState error={list.error} onRetry={reload} />}
      {error && <p role="alert">{error}</p>}
      {list.status === 'ready' &&
        (list.data.length === 0 ? (
          <EmptyState title="No concerns waiting" />
        ) : (
          <ul className="plain-list">
            {list.data.map((c) => (
              <li key={c.id}>
                <p>
                  <strong>{c.studentName}</strong>{' '}
                  <span className="muted">
                    {CATEGORIES[c.category] ?? c.category}, raised by {c.raisedBy} on{' '}
                    {c.raisedAt.slice(0, 10)}
                  </span>
                </p>
                <p>{c.description}</p>
                {declining === c.id ? (
                  <>
                    <Field label="Reason for declining" hint="At least 5 characters">
                      {(p) => <input {...p} value={note} onChange={(e) => setNote(e.target.value)} />}
                    </Field>
                    <p className="form__actions">
                      <Button
                        disabled={note.trim().length < 5}
                        onClick={() =>
                          void act(`/api/v1/support-concerns/${c.id}/decline`, { note: note.trim() })
                        }
                      >
                        {`Confirm decline for ${c.studentName}`}
                      </Button>{' '}
                      <Button variant="quiet" onClick={() => setDeclining(null)}>
                        Cancel
                      </Button>
                    </p>
                  </>
                ) : (
                  <p className="form__actions">
                    <Button
                      onClick={() =>
                        void act(`/api/v1/support-concerns/${c.id}/take`, {}, (r) => onTaken(r.id))
                      }
                    >{`Take on ${c.studentName}'s concern`}</Button>{' '}
                    <Button variant="quiet" onClick={() => setDeclining(c.id)}>
                      {`Decline ${c.studentName}'s concern`}
                    </Button>
                  </p>
                )}
              </li>
            ))}
          </ul>
        ))}
    </section>
  );
}
