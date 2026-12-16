import { useState } from 'react';
import { ApiError, apiRequest } from '../api/client';
import type { Siblings, StudentListItem } from '../api/types';
import { useApiSession } from '../app/session';
import { useApiResource } from '../app/useApiResource';
import { Button } from '../components/Button';
import { Field } from '../components/Field';
import { ErrorState, LoadingState } from '../components/States';

const message = (e: unknown) => (e instanceof ApiError ? e.detail : 'Something went wrong. Try again.');

/** M03 brothers and sisters: who shares a household or a guardian with this child, and (for the office) linking them. */
export function StudentSiblings({
  studentId,
  studentName,
  yearId,
  canManage,
}: {
  studentId: string;
  studentName: string;
  yearId: string | null;
  canManage: boolean;
}) {
  const session = useApiSession();
  const [data, reload] = useApiResource<Siblings>(`/api/v1/students/${studentId}/siblings`);
  const [error, setError] = useState<string | null>(null);
  const [query, setQuery] = useState('');
  const [submitted, setSubmitted] = useState('');
  const [found] = useApiResource<{ students: StudentListItem[] }>(
    submitted && yearId
      ? `/api/v1/academic-years/${yearId}/students?limit=8&q=${encodeURIComponent(submitted)}`
      : null,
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
  const link = (siblingId: string) => post(`/api/v1/students/${studentId}/household`, { siblingId });

  return (
    <section className="section panel" aria-labelledby="siblings-h">
      <h2 id="siblings-h" className="section__title">
        Brothers and sisters
      </h2>
      {data.status === 'loading' && <LoadingState label="Loading brothers and sisters" />}
      {data.status === 'error' && <ErrorState error={data.error} onRetry={reload} />}
      {data.status === 'ready' && (
        <>
          <p className="muted">
            {data.data.households.length === 0
              ? 'Not in a household.'
              : `Household: ${data.data.households.join(', ')}`}{' '}
            {canManage && data.data.households.length > 0 && (
              <Button
                variant="quiet"
                aria-label={`Take ${studentName} out of their household`}
                onClick={() => void post(`/api/v1/students/${studentId}/household/leave`)}
              >
                Leave household
              </Button>
            )}
          </p>
          {data.data.siblings.length === 0 ? (
            <p className="muted">No brothers or sisters found.</p>
          ) : (
            <ul className="plain-list" aria-label="Brothers and sisters">
              {data.data.siblings.map((x) => (
                <li key={x.id}>
                  <strong>{x.displayName}</strong>{' '}
                  <span className="muted">{x.placement ?? 'not placed'}</span>{' '}
                  <span className="muted">
                    {x.sameHousehold ? 'Same household' : 'Shares a parent'}
                    {x.guardians.length > 0 ? `, parents ${x.guardians.join(' and ')}` : ''}
                  </span>{' '}
                  {canManage && !x.sameHousehold && (
                    <Button
                      variant="quiet"
                      aria-label={`Put ${x.displayName} in the same household`}
                      onClick={() => void link(x.id)}
                    >
                      Link household
                    </Button>
                  )}
                </li>
              ))}
            </ul>
          )}
        </>
      )}
      {error && <p role="alert">{error}</p>}
      {canManage && yearId && (
        <>
          <div className="form form--inline">
            <Field label="Find a brother or sister">
              {(p) => <input {...p} value={query} onChange={(e) => setQuery(e.target.value)} />}
            </Field>
            <Button disabled={query.trim().length < 2} onClick={() => setSubmitted(query.trim())}>
              Search
            </Button>
          </div>
          {found.status === 'ready' && (
            <ul className="plain-list">
              {found.data.students
                .filter((x) => x.id !== studentId)
                .map((x) => (
                  <li key={x.id}>
                    {x.displayName}{' '}
                    <Button
                      variant="quiet"
                      onClick={() => {
                        void link(x.id).then((ok) => {
                          if (ok) {
                            setSubmitted('');
                            setQuery('');
                          }
                        });
                      }}
                    >{`Link ${x.displayName}`}</Button>
                  </li>
                ))}
            </ul>
          )}
        </>
      )}
    </section>
  );
}
