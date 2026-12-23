import { useState } from 'react';
import { ApiError, apiRequest } from '../api/client';
import type { HouseLeader, HouseView, StudentListItem } from '../api/types';
import { useApiSession } from '../app/session';
import { useApiResource } from '../app/useApiResource';
import { Button } from '../components/Button';
import { Field } from '../components/Field';
import { ErrorState, LoadingState } from '../components/States';

const POSTS = { CAPTAIN: 'Captain', VICE_CAPTAIN: 'Vice-captain' } as const;
const message = (e: unknown) => (e instanceof ApiError ? e.detail : 'Something went wrong. Try again.');

/** M18: each house's captain and vice-captain, chosen by the office from the children in that house. */
export function HouseLeaders({
  campusId,
  yearId,
  canManage,
  houses,
}: {
  campusId: string;
  yearId: string;
  canManage: boolean;
  houses: HouseView[];
}) {
  const session = useApiSession();
  const [leaders, reload] = useApiResource<HouseLeader[]>(`/api/v1/campuses/${campusId}/house-leaders`);
  const [houseId, setHouseId] = useState('');
  const [role, setRole] = useState<keyof typeof POSTS>('CAPTAIN');
  const [query, setQuery] = useState('');
  const [submitted, setSubmitted] = useState('');
  const [found] = useApiResource<{ students: StudentListItem[] }>(
    submitted ? `/api/v1/academic-years/${yearId}/students?limit=8&q=${encodeURIComponent(submitted)}` : null,
  );
  const [error, setError] = useState<string | null>(null);
  const active = houses.filter((h) => h.status === 'ACTIVE');
  const target = houseId || active[0]?.id || '';

  async function run(fn: () => Promise<unknown>) {
    setError(null);
    try {
      await fn();
      reload();
    } catch (e) {
      setError(message(e));
    }
  }

  return (
    <section aria-labelledby="leaders-h">
      <h3 id="leaders-h">House captains</h3>
      {leaders.status === 'loading' && <LoadingState label="Loading house captains" />}
      {leaders.status === 'error' && <ErrorState error={leaders.error} onRetry={reload} />}
      {leaders.status === 'ready' &&
        (leaders.data.length === 0 ? (
          <p className="muted">No captains appointed yet.</p>
        ) : (
          <ul className="plain-list" aria-label="House captains">
            {leaders.data.map((l) => (
              <li key={`${l.houseId}-${l.role}`}>
                {l.house}: {POSTS[l.role]} {l.student}{' '}
                {canManage && (
                  <Button
                    variant="quiet"
                    onClick={() =>
                      void run(() =>
                        apiRequest(session, `/api/v1/houses/${l.houseId}/leaders/${l.role}/end`, {
                          method: 'POST',
                        }),
                      )
                    }
                  >{`End ${POSTS[l.role]} of ${l.house}`}</Button>
                )}
              </li>
            ))}
          </ul>
        ))}
      {error && <p role="alert">{error}</p>}
      {canManage && active.length > 0 && (
        <div className="form form--inline" role="group" aria-label="Appoint a house captain">
          <Field label="House for the post">
            {(p) => (
              <select {...p} value={target} onChange={(e) => setHouseId(e.target.value)}>
                {active.map((h) => (
                  <option key={h.id} value={h.id}>
                    {h.name}
                  </option>
                ))}
              </select>
            )}
          </Field>
          <Field label="Post">
            {(p) => (
              <select {...p} value={role} onChange={(e) => setRole(e.target.value as keyof typeof POSTS)}>
                <option value="CAPTAIN">Captain</option>
                <option value="VICE_CAPTAIN">Vice-captain</option>
              </select>
            )}
          </Field>
          <Field label="Find a child for the post">
            {(p) => <input {...p} value={query} onChange={(e) => setQuery(e.target.value)} />}
          </Field>
          <Button disabled={query.trim().length < 2} onClick={() => setSubmitted(query.trim())}>
            Search for the child
          </Button>
          {found.status === 'ready' && (
            <ul className="plain-list">
              {found.data.students.map((s) => (
                <li key={s.id}>
                  <Button
                    variant="quiet"
                    onClick={() =>
                      void run(() =>
                        apiRequest(session, `/api/v1/houses/${target}/leaders`, {
                          method: 'PUT',
                          body: { role, studentId: s.id },
                        }),
                      )
                    }
                  >{`Appoint ${s.displayName}`}</Button>
                </li>
              ))}
            </ul>
          )}
        </div>
      )}
    </section>
  );
}
