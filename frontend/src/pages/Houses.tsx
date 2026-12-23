import { useState } from 'react';
import { ApiError, apiRequest } from '../api/client';
import type { HousePoint, HouseStanding, HouseView, StudentListItem } from '../api/types';
import { useApiSession } from '../app/session';
import { useApiResource } from '../app/useApiResource';
import { Button } from '../components/Button';
import { Field } from '../components/Field';
import { HouseLeaders } from './HouseLeaders';
import { EmptyState, ErrorState, LoadingState } from '../components/States';

const message = (e: unknown) => (e instanceof ApiError ? e.detail : 'Something went wrong. Try again.');

/** M18 houses: the table of the year, points for children, and (for the office) the houses and who is in them. */
export function Houses({
  campusId,
  yearId,
  canManage,
}: {
  campusId: string;
  yearId: string;
  canManage: boolean;
}) {
  const [standings, reloadStandings] = useApiResource<HouseStanding[]>(
    `/api/v1/campuses/${campusId}/house-standings?yearId=${yearId}`,
  );
  const [recent, reloadRecent] = useApiResource<HousePoint[]>(
    `/api/v1/campuses/${campusId}/house-points?yearId=${yearId}`,
  );
  const [houses, reloadHouses] = useApiResource<HouseView[]>(`/api/v1/campuses/${campusId}/houses`);
  const reload = () => {
    reloadStandings();
    reloadRecent();
    reloadHouses();
  };
  return (
    <section aria-labelledby="house-h">
      <h2 id="house-h">Houses</h2>
      {standings.status === 'loading' && <LoadingState label="Loading houses" />}
      {standings.status === 'error' && <ErrorState error={standings.error} onRetry={reloadStandings} />}
      {standings.status === 'ready' &&
        (standings.data.length === 0 ? (
          <EmptyState title="No houses yet" />
        ) : (
          <ol className="plain-list" aria-label="House table">
            {standings.data.map((s) => (
              <li key={s.houseId}>
                <strong>{s.name}</strong> <span className="muted">{s.points} points</span>
              </li>
            ))}
          </ol>
        ))}
      <Award campusId={campusId} yearId={yearId} canManage={canManage} houses={houses} onDone={reload} />
      {recent.status === 'ready' && recent.data.length > 0 && (
        <ul className="plain-list" aria-label="Recent house points">
          {recent.data.slice(0, 8).map((p) => (
            <li key={p.id}>
              {p.points > 0 ? `+${p.points}` : p.points} to {p.house}
              {p.student ? ` for ${p.student}` : ''}: {p.reason}{' '}
              <span className="muted">({p.awardedBy})</span>
            </li>
          ))}
        </ul>
      )}
      {houses.status === 'ready' && (
        <HouseLeaders campusId={campusId} yearId={yearId} canManage={canManage} houses={houses.data} />
      )}
      {canManage && <NewHouse campusId={campusId} onSaved={reload} />}
    </section>
  );
}

function NewHouse({ campusId, onSaved }: { campusId: string; onSaved: () => void }) {
  const session = useApiSession();
  const [name, setName] = useState('');
  const [error, setError] = useState<string | null>(null);
  const save = async () => {
    setError(null);
    try {
      await apiRequest(session, `/api/v1/campuses/${campusId}/houses`, {
        method: 'POST',
        body: { name: name.trim() },
      });
      setName('');
      onSaved();
    } catch (e) {
      setError(message(e));
    }
  };
  return (
    <div className="form form--inline">
      <Field label="New house name" error={error ?? undefined}>
        {(p) => <input {...p} value={name} maxLength={40} onChange={(e) => setName(e.target.value)} />}
      </Field>
      <Button disabled={name.trim().length < 2} onClick={() => void save()}>
        Add house
      </Button>
    </div>
  );
}

function Award({
  campusId,
  yearId,
  canManage,
  houses,
  onDone,
}: {
  campusId: string;
  yearId: string;
  canManage: boolean;
  houses: ReturnType<typeof useApiResource<HouseView[]>>[0];
  onDone: () => void;
}) {
  const session = useApiSession();
  const [query, setQuery] = useState('');
  const [submitted, setSubmitted] = useState('');
  const [child, setChild] = useState<StudentListItem | null>(null);
  const [points, setPoints] = useState('');
  const [reason, setReason] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [note, setNote] = useState<string | null>(null);
  const [found] = useApiResource<{ students: StudentListItem[] }>(
    submitted ? `/api/v1/academic-years/${yearId}/students?limit=8&q=${encodeURIComponent(submitted)}` : null,
  );
  const n = Number(points);
  const valid =
    child !== null && Number.isInteger(n) && n !== 0 && Math.abs(n) <= 100 && reason.trim().length >= 3;
  const run = async (fn: () => Promise<unknown>, done: string) => {
    setError(null);
    setNote(null);
    try {
      await fn();
      setNote(done);
      onDone();
    } catch (e) {
      setError(message(e));
    }
  };
  return (
    <form
      aria-label="Award house points"
      className="form"
      onSubmit={(e) => {
        e.preventDefault();
        if (!valid) return;
        void run(
          () =>
            apiRequest(session, `/api/v1/campuses/${campusId}/house-points`, {
              method: 'POST',
              body: { academicYearId: yearId, studentId: child.id, points: n, reason: reason.trim() },
            }),
          'Points recorded.',
        ).then(() => {
          setPoints('');
          setReason('');
        });
      }}
    >
      <h3>Points and house for a child</h3>
      <div className="form form--inline">
        <Field label="Find a child for points">
          {(p) => <input {...p} value={query} onChange={(e) => setQuery(e.target.value)} />}
        </Field>
        <Button type="button" disabled={query.trim().length < 2} onClick={() => setSubmitted(query.trim())}>
          Search for child
        </Button>
      </div>
      {found.status === 'ready' && !child && (
        <ul className="plain-list">
          {found.data.students.map((s) => (
            <li key={s.id}>
              <Button
                type="button"
                variant="quiet"
                onClick={() => setChild(s)}
              >{`Choose ${s.displayName}`}</Button>
            </li>
          ))}
        </ul>
      )}
      {child && (
        <>
          <p>
            <strong>{child.displayName}</strong>
          </p>
          {canManage && houses.status === 'ready' && (
            <p>
              {houses.data
                .filter((h) => h.status === 'ACTIVE')
                .map((h) => (
                  <Button
                    key={h.id}
                    type="button"
                    variant="quiet"
                    onClick={() =>
                      void run(
                        () =>
                          apiRequest(session, `/api/v1/houses/${h.id}/members`, {
                            method: 'PUT',
                            body: { studentId: child.id },
                          }),
                        `${child.displayName} is in ${h.name}.`,
                      )
                    }
                  >{`Put in ${h.name}`}</Button>
                ))}
            </p>
          )}
          <Field label="Points (negative takes away)">
            {(p) => (
              <input {...p} inputMode="numeric" value={points} onChange={(e) => setPoints(e.target.value)} />
            )}
          </Field>
          <Field label="Reason for the points">
            {(p) => (
              <input {...p} value={reason} maxLength={200} onChange={(e) => setReason(e.target.value)} />
            )}
          </Field>
          <Button type="submit" disabled={!valid}>
            Record points
          </Button>
        </>
      )}
      {error && <p role="alert">{error}</p>}
      {note && <p role="status">{note}</p>}
    </form>
  );
}
