import { useState } from 'react';
import { ApiError, apiRequest } from '../api/client';
import type { StandingPass } from '../api/types';
import { useApiSession } from '../app/session';
import { useApiResource } from '../app/useApiResource';
import { Button } from '../components/Button';
import { Field } from '../components/Field';
import { formatDay } from '../lib/format';

const message = (e: unknown) => (e instanceof ApiError ? e.detail : 'Something went wrong. Try again.');
const DAYS = ['Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat', 'Sun'];
export const daysLine = (days: number[]) =>
  [...days]
    .sort()
    .map((d) => DAYS[d - 1])
    .join(', ');

/** M21: regular guests (a weekly vendor, a visiting coach). Staff vouch for them; the gate checks them in once a day. */
export function StandingPasses({
  campusId,
  canRecord,
  canVouch,
  onChanged,
}: {
  campusId: string;
  canRecord: boolean;
  canVouch: boolean;
  onChanged: () => void;
}) {
  const session = useApiSession();
  const base = `/api/v1/campuses/${campusId}/standing-passes`;
  const [gate, reloadGate] = useApiResource<StandingPass[]>(canRecord ? `${base}?view=today` : null);
  const [mine, reloadMine] = useApiResource<StandingPass[]>(canVouch ? `${base}?view=mine` : null);
  const [error, setError] = useState<string | null>(null);
  const [name, setName] = useState('');
  const [org, setOrg] = useState('');
  const [purpose, setPurpose] = useState('');
  const [days, setDays] = useState<number[]>([]);
  const [from, setFrom] = useState('');
  const [until, setUntil] = useState('');
  const [badge, setBadge] = useState('');

  async function act(path: string, body: unknown, after?: () => void) {
    setError(null);
    try {
      await apiRequest(session, path, { method: 'POST', body });
      after?.();
      reloadGate();
      reloadMine();
      onChanged();
    } catch (e) {
      setError(message(e));
    }
  }
  const gateList = gate.status === 'ready' && Array.isArray(gate.data) ? gate.data : [];
  const mineList = mine.status === 'ready' && Array.isArray(mine.data) ? mine.data : [];
  if (!canRecord && !canVouch) return null;
  return (
    <section aria-labelledby="regular-guests-h">
      <h2 id="regular-guests-h">Regular guests</h2>
      {error && (
        <p className="notice" role="alert">
          {error}
        </p>
      )}
      {canRecord && (
        <>
          <h3>Due today</h3>
          {gateList.length === 0 ? (
            <p className="muted">No regular guest is due today, or they have all arrived.</p>
          ) : (
            <ul className="plain-list">
              {gateList.map((p) => (
                <li key={p.id}>
                  <strong>{p.visitorName}</strong>{' '}
                  <span className="muted">
                    {p.purpose}, to see {p.host}
                  </span>
                  <div className="form form--inline">
                    <Field label={`Badge for ${p.visitorName}`} hint="Optional">
                      {(f) => <input {...f} value={badge} onChange={(e) => setBadge(e.target.value)} />}
                    </Field>
                    <Button
                      onClick={() =>
                        void act(
                          `/api/v1/standing-passes/${p.id}/arrive`,
                          { badgeNo: badge.trim() || undefined },
                          () => setBadge(''),
                        )
                      }
                    >{`Check in ${p.visitorName}`}</Button>
                  </div>
                </li>
              ))}
            </ul>
          )}
        </>
      )}
      {canVouch && (
        <>
          <h3>Your passes</h3>
          {mineList.length === 0 ? (
            <p className="muted">You have not vouched for any regular guest.</p>
          ) : (
            <ul className="plain-list">
              {mineList.map((p) => (
                <li key={p.id}>
                  <strong>{p.visitorName}</strong>{' '}
                  <span className="muted">
                    {daysLine(p.weekdays)}, {formatDay(p.validFrom)} to {formatDay(p.validUntil)}
                  </span>{' '}
                  <Button variant="quiet" onClick={() => void act(`/api/v1/standing-passes/${p.id}/end`, {})}>
                    {`End pass for ${p.visitorName}`}
                  </Button>
                </li>
              ))}
            </ul>
          )}
          <h3>Vouch for a regular guest</h3>
          <div className="form form--inline">
            <Field label="Regular guest name">
              {(f) => <input {...f} value={name} onChange={(e) => setName(e.target.value)} />}
            </Field>
            <Field label="Organisation" hint="Optional">
              {(f) => <input {...f} value={org} onChange={(e) => setOrg(e.target.value)} />}
            </Field>
            <Field label="Purpose">
              {(f) => <input {...f} value={purpose} onChange={(e) => setPurpose(e.target.value)} />}
            </Field>
            <Field label="From">
              {(f) => <input {...f} type="date" value={from} onChange={(e) => setFrom(e.target.value)} />}
            </Field>
            <Field label="Until" hint="At most a year later">
              {(f) => <input {...f} type="date" value={until} onChange={(e) => setUntil(e.target.value)} />}
            </Field>
          </div>
          <fieldset>
            <legend>Days they come</legend>
            {DAYS.map((d, i) => (
              <label key={d}>
                <input
                  type="checkbox"
                  checked={days.includes(i + 1)}
                  onChange={(e) =>
                    setDays(e.target.checked ? [...days, i + 1] : days.filter((x) => x !== i + 1))
                  }
                />{' '}
                {d}{' '}
              </label>
            ))}
          </fieldset>
          <p className="form__actions">
            <Button
              variant="primary"
              disabled={
                name.trim().length < 2 || purpose.trim().length < 2 || days.length === 0 || !from || !until
              }
              onClick={() =>
                void act(
                  base,
                  {
                    visitorName: name.trim(),
                    organisation: org.trim() || undefined,
                    purpose: purpose.trim(),
                    weekdays: [...days].sort(),
                    validFrom: from,
                    validUntil: until,
                  },
                  () => {
                    setName('');
                    setOrg('');
                    setPurpose('');
                    setDays([]);
                  },
                )
              }
            >
              Add regular guest
            </Button>
          </p>
        </>
      )}
    </section>
  );
}
