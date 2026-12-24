import { useState } from 'react';
import { ApiError, apiRequest } from '../api/client';
import type { ApiKey, ApiKeyUsage } from '../api/types';
import { useApiSession } from '../app/session';
import { useApiResource } from '../app/useApiResource';
import { Button } from '../components/Button';
import { Field } from '../components/Field';
import { formatDateTime } from '../lib/format';

export const KEY_GROUPS: [string, string][] = [
  ['students', 'Students and guardians'],
  ['attendance', 'Attendance'],
  ['fees', 'Fees'],
  ['academics', 'Academics'],
  ['staff', 'Staff'],
  ['visitors', 'Visitors'],
  ['activities', 'Activities'],
  ['transport', 'Transport'],
  ['notices', 'Notices'],
];

/** M27: how much a key has been used in the last three days, and its hourly limit. */
export function KeyUsage({ k, onChanged }: { k: ApiKey; onChanged: () => void }) {
  const session = useApiSession();
  const [open, setOpen] = useState(false);
  const [usage, reload] = useApiResource<ApiKeyUsage>(open ? `/api/v1/api-keys/${k.id}/usage` : null);
  const [limit, setLimit] = useState('');
  const [problem, setProblem] = useState<string | null>(null);
  const n = Number(limit);
  const [groups, setGroups] = useState<string[]>(k.scopes ?? []);

  async function save() {
    setProblem(null);
    try {
      await apiRequest(session, `/api/v1/api-keys/${k.id}/limit`, {
        method: 'POST',
        body: { hourlyLimit: n },
      });
      setLimit('');
      reload();
      onChanged();
    } catch (e) {
      setProblem(e instanceof ApiError ? e.detail : 'Something went wrong. Try again.');
    }
  }

  async function saveGroups() {
    setProblem(null);
    try {
      await apiRequest(session, `/api/v1/api-keys/${k.id}/scopes`, {
        method: 'POST',
        body: { scopes: groups },
      });
      onChanged();
    } catch (e) {
      setProblem(e instanceof ApiError ? e.detail : 'Something went wrong. Try again.');
    }
  }

  return (
    <>
      <Button variant="quiet" onClick={() => setOpen(!open)}>
        {open ? `Hide usage of ${k.name}` : `Usage of ${k.name}`}
      </Button>
      {open && usage.status === 'ready' && (
        <div>
          <p>
            Limit {usage.data.hourlyLimit} requests an hour. This hour: {usage.data.requestsThisHour}.
          </p>
          {usage.data.hours.length === 0 ? (
            <p className="muted">No requests in the last three days.</p>
          ) : (
            <ul className="plain-list">
              {usage.data.hours.slice(0, 24).map((h) => (
                <li key={h.hour}>
                  {formatDateTime(h.hour)}: {h.requests} served
                  {h.blocked > 0 ? `, ${h.blocked} refused` : ''}
                </li>
              ))}
            </ul>
          )}
          <div className="form form--inline">
            <Field label={`New hourly limit for ${k.name}`} hint="10 to 100000">
              {(p) => (
                <input
                  {...p}
                  type="number"
                  min={10}
                  max={100000}
                  value={limit}
                  onChange={(e) => setLimit(e.target.value)}
                />
              )}
            </Field>
            <Button variant="secondary" disabled={!(n >= 10 && n <= 100000)} onClick={() => void save()}>
              Change the limit
            </Button>
          </div>
          <fieldset>
            <legend>{`Parts of the system ${k.name} may read`}</legend>
            <p className="muted">Tick none to allow everything its role allows.</p>
            {KEY_GROUPS.map(([id, label]) => (
              <label key={id}>
                <input
                  type="checkbox"
                  checked={groups.includes(id)}
                  onChange={(e) =>
                    setGroups(e.target.checked ? [...groups, id] : groups.filter((g) => g !== id))
                  }
                />{' '}
                {label}{' '}
              </label>
            ))}
          </fieldset>
          <Button variant="secondary" onClick={() => void saveGroups()}>
            {`Save the parts for ${k.name}`}
          </Button>
          {problem && <p role="alert">{problem}</p>}
        </div>
      )}
    </>
  );
}
