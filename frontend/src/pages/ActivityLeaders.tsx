import { useState } from 'react';
import { ApiError, apiRequest } from '../api/client';
import type { StaffMember } from '../api/types';
import { useApiSession } from '../app/session';
import { useApiResource } from '../app/useApiResource';
import { Button } from '../components/Button';
import { Field } from '../components/Field';

interface Leader {
  id: string;
  personId: string;
  name: string;
}

const message = (e: unknown) => (e instanceof ApiError ? e.detail : 'Something went wrong. Try again.');

/** The staff who lead an activity (up to three). The campus office appoints and ends them. */
export function ActivityLeaders({
  activityId,
  campusId,
  canManage,
}: {
  activityId: string;
  campusId: string;
  canManage: boolean;
}) {
  const session = useApiSession();
  const [leaders, reload] = useApiResource<Leader[]>(`/api/v1/activities/${activityId}/leaders`);
  const [staff] = useApiResource<StaffMember[]>(canManage ? `/api/v1/campuses/${campusId}/staff` : null);
  const [pick, setPick] = useState('');
  const [error, setError] = useState<string | null>(null);
  const list = leaders.status === 'ready' && Array.isArray(leaders.data) ? leaders.data : [];
  const people =
    staff.status === 'ready' && Array.isArray(staff.data)
      ? staff.data.filter((s) => s.status === 'ACTIVE' && !list.some((l) => l.personId === s.personId))
      : [];

  async function act(path: string, body: unknown) {
    setError(null);
    try {
      await apiRequest(session, path, { method: 'POST', body });
      setPick('');
      reload();
    } catch (e) {
      setError(message(e));
    }
  }
  return (
    <section aria-label="Activity leaders">
      <h3>Leaders</h3>
      {list.length === 0 ? (
        <p className="muted">No leader has been appointed.</p>
      ) : (
        <ul className="plain-list">
          {list.map((l) => (
            <li key={l.id}>
              {l.name}{' '}
              {canManage && (
                <Button variant="quiet" onClick={() => void act(`/api/v1/activity-leaders/${l.id}/end`, {})}>
                  {`Remove leader ${l.name}`}
                </Button>
              )}
            </li>
          ))}
        </ul>
      )}
      {canManage && list.length < 3 && people.length > 0 && (
        <div className="form form--inline">
          <Field label="Appoint a leader">
            {(p) => (
              <select {...p} value={pick} onChange={(e) => setPick(e.target.value)}>
                <option value="">Choose a member of staff</option>
                {people.map((s) => (
                  <option key={s.personId} value={s.personId}>
                    {s.name}
                  </option>
                ))}
              </select>
            )}
          </Field>
          <Button
            variant="secondary"
            disabled={!pick}
            onClick={() => void act(`/api/v1/activities/${activityId}/leaders`, { personId: pick })}
          >
            Appoint
          </Button>
        </div>
      )}
      {error && <p role="alert">{error}</p>}
    </section>
  );
}
