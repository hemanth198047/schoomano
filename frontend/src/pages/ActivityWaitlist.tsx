import { useState } from 'react';
import { ApiError, apiRequest } from '../api/client';
import type { StudentListItem, WaitlistEntry } from '../api/types';
import { useApiSession } from '../app/session';
import { useApiResource } from '../app/useApiResource';
import { Button } from '../components/Button';
import { Field } from '../components/Field';
import { ErrorState, LoadingState } from '../components/States';

const message = (e: unknown) => (e instanceof ApiError ? e.detail : 'Something went wrong. Try again.');

/** M18 waiting list: for a full activity, the office queues children and the first in line takes the next seat. */
export function ActivityWaitlist({
  activityId,
  yearId,
  onSeatTaken,
}: {
  activityId: string;
  yearId: string;
  onSeatTaken: () => void;
}) {
  const session = useApiSession();
  const [list, reload] = useApiResource<WaitlistEntry[]>(`/api/v1/activities/${activityId}/waitlist`);
  const [error, setError] = useState<string | null>(null);
  const [query, setQuery] = useState('');
  const [submitted, setSubmitted] = useState('');
  const [found] = useApiResource<{ students: StudentListItem[] }>(
    submitted ? `/api/v1/academic-years/${yearId}/students?limit=8&q=${encodeURIComponent(submitted)}` : null,
  );

  async function post(path: string, body?: unknown) {
    setError(null);
    try {
      await apiRequest(session, path, { method: 'POST', body });
      reload();
      return true;
    } catch (e) {
      setError(message(e));
      return false;
    }
  }

  return (
    <section aria-labelledby={`wl-${activityId}`}>
      <h3 id={`wl-${activityId}`}>Waiting list</h3>
      {list.status === 'loading' && <LoadingState label="Loading waiting list" />}
      {list.status === 'error' && <ErrorState error={list.error} onRetry={reload} />}
      {list.status === 'ready' &&
        (list.data.length === 0 ? (
          <p className="muted">Nobody is waiting.</p>
        ) : (
          <ol className="plain-list" aria-label="Waiting list">
            {list.data.map((w) => (
              <li key={w.id}>
                {w.name}{' '}
                {w.position === 1 && (
                  <Button
                    variant="quiet"
                    onClick={() => {
                      void post(`/api/v1/activity-waitlist/${w.id}/promote`).then(
                        (ok) => ok && onSeatTaken(),
                      );
                    }}
                  >{`Give ${w.name} the seat`}</Button>
                )}
                <Button variant="quiet" onClick={() => void post(`/api/v1/activity-waitlist/${w.id}/remove`)}>
                  {`Take ${w.name} off the list`}
                </Button>
              </li>
            ))}
          </ol>
        ))}
      {error && <p role="alert">{error}</p>}
      <div className="form form--inline">
        <Field label="Find a child to wait">
          {(p) => <input {...p} value={query} onChange={(e) => setQuery(e.target.value)} />}
        </Field>
        <Button disabled={query.trim().length < 2} onClick={() => setSubmitted(query.trim())}>
          Search
        </Button>
      </div>
      {found.status === 'ready' && (
        <ul className="plain-list">
          {found.data.students.map((s) => (
            <li key={s.id}>
              {s.displayName}{' '}
              <Button
                variant="quiet"
                onClick={() => {
                  void post(`/api/v1/activities/${activityId}/waitlist`, { studentId: s.id }).then((ok) => {
                    if (ok) {
                      setSubmitted('');
                      setQuery('');
                    }
                  });
                }}
              >{`Queue ${s.displayName}`}</Button>
            </li>
          ))}
        </ul>
      )}
    </section>
  );
}
