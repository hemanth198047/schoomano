import { useState } from 'react';
import { AttachedFiles } from '../components/AttachedFiles';
import { ApiError, apiRequest } from '../api/client';
import type { StaffContract, StaffExit, StaffMember } from '../api/types';
import { useApiSession } from '../app/session';
import { useApiResource } from '../app/useApiResource';
import { Button } from '../components/Button';
import { Field } from '../components/Field';
import { ErrorState, LoadingState } from '../components/States';
import { formatDay } from '../lib/format';

const KINDS = {
  PERMANENT: 'Permanent',
  FIXED_TERM: 'Fixed term',
  PROBATION: 'Probation',
  CONSULTANT: 'Consultant',
} as const;
const CLEARANCES: Record<string, string> = {
  HAND_OVER: 'Hand-over done',
  ASSETS_RETURNED: 'Assets returned',
  FINANCE_CLEARED: 'Finance cleared',
  ACCESS_REMOVED: 'Access removed',
};
const message = (e: unknown) => (e instanceof ApiError ? e.detail : 'Something went wrong. Try again.');

/** B159: a staff member's contracts and the steps for leaving. Office only. */
export function StaffRecord({ campusId, staff }: { campusId: string; staff: StaffMember[] }) {
  const [personId, setPersonId] = useState('');
  const chosen = staff.find((s) => s.personId === personId);
  return (
    <section aria-labelledby="record-h">
      <h2 id="record-h">Contracts and leaving</h2>
      <Field label="Staff member">
        {(p) => (
          <select {...p} value={personId} onChange={(e) => setPersonId(e.target.value)}>
            <option value="">Choose…</option>
            {staff.map((s) => (
              <option key={s.personId} value={s.personId}>
                {s.name}
                {s.status === 'LEFT' ? ' (left)' : ''}
              </option>
            ))}
          </select>
        )}
      </Field>
      {chosen && <Record key={chosen.personId} campusId={campusId} person={chosen} />}
    </section>
  );
}

function Record({ campusId, person }: { campusId: string; person: StaffMember }) {
  const session = useApiSession();
  const base = `/api/v1/campuses/${campusId}/staff/${person.personId}`;
  const [contracts, reloadContracts] = useApiResource<StaffContract[]>(`${base}/contracts`);
  const [exit, reloadExit] = useApiResource<StaffExit>(`${base}/exit`);
  const [kind, setKind] = useState<keyof typeof KINDS>('PERMANENT');
  const [startsOn, setStartsOn] = useState('');
  const [endsOn, setEndsOn] = useState('');
  const [lastDay, setLastDay] = useState('');
  const [reason, setReason] = useState('');
  const [error, setError] = useState<string | null>(null);

  async function run(fn: () => Promise<unknown>) {
    setError(null);
    try {
      await fn();
      reloadContracts();
      reloadExit();
    } catch (e) {
      setError(message(e));
    }
  }
  const current = exit.status === 'ready' && exit.data.status === 'OPEN' ? exit.data : null;

  return (
    <div>
      <h3>{`Contracts of ${person.name}`}</h3>
      {contracts.status === 'loading' && <LoadingState label="Loading contracts" />}
      {contracts.status === 'error' && <ErrorState error={contracts.error} onRetry={reloadContracts} />}
      {contracts.status === 'ready' &&
        (contracts.data.length === 0 ? (
          <p className="muted">No contract recorded.</p>
        ) : (
          <ul className="plain-list" aria-label="Contracts">
            {contracts.data.map((c) => (
              <li key={c.id}>
                {KINDS[c.kind]}, from {formatDay(c.startsOn)}
                {c.endsOn ? ` to ${formatDay(c.endsOn)}` : ''}
                {c.status === 'ENDED' && c.closedOn ? `, closed ${formatDay(c.closedOn)}` : ', running'}
                <AttachedFiles
                  path={`/api/v1/contracts/${c.id}/files`}
                  what={`${KINDS[c.kind].toLowerCase()} contract from ${formatDay(c.startsOn)}`}
                  canAdd
                />
              </li>
            ))}
          </ul>
        ))}
      {error && <p role="alert">{error}</p>}
      {person.status === 'ACTIVE' && (
        <>
          <div className="form form--inline" role="group" aria-label="Record a contract">
            <Field label="Kind of contract">
              {(p) => (
                <select {...p} value={kind} onChange={(e) => setKind(e.target.value as keyof typeof KINDS)}>
                  {Object.entries(KINDS).map(([k, v]) => (
                    <option key={k} value={k}>
                      {v}
                    </option>
                  ))}
                </select>
              )}
            </Field>
            <Field label="Contract starts">
              {(p) => (
                <input {...p} type="date" value={startsOn} onChange={(e) => setStartsOn(e.target.value)} />
              )}
            </Field>
            <Field label="Contract ends" hint="Needed unless permanent">
              {(p) => <input {...p} type="date" value={endsOn} onChange={(e) => setEndsOn(e.target.value)} />}
            </Field>
            <Button
              disabled={!startsOn}
              onClick={() =>
                void run(() =>
                  apiRequest(session, `${base}/contracts`, {
                    method: 'POST',
                    body: { kind, startsOn, endsOn: endsOn || undefined },
                  }),
                )
              }
            >
              Record contract
            </Button>
          </div>
          {!current ? (
            <div className="form form--inline" role="group" aria-label="Start leaving">
              <Field label="Last day">
                {(p) => (
                  <input {...p} type="date" value={lastDay} onChange={(e) => setLastDay(e.target.value)} />
                )}
              </Field>
              <Field label="Reason for leaving">
                {(p) => <input {...p} value={reason} onChange={(e) => setReason(e.target.value)} />}
              </Field>
              <Button
                variant="quiet"
                disabled={!lastDay || reason.trim().length < 3}
                onClick={() =>
                  void run(() =>
                    apiRequest(session, `${base}/exit`, {
                      method: 'POST',
                      body: { lastDay, reason: reason.trim() },
                    }),
                  )
                }
              >
                Start leaving
              </Button>
            </div>
          ) : (
            <div>
              <p>
                Leaving on {formatDay(current.lastDay)}: {current.reason}
              </p>
              <ul className="plain-list" aria-label="Clearances">
                {current.remaining.map((item) => (
                  <li key={item}>
                    {CLEARANCES[item]}{' '}
                    <Button
                      variant="quiet"
                      onClick={() =>
                        void run(() =>
                          apiRequest(session, `/api/v1/staff-exits/${current.id}/clear`, {
                            method: 'POST',
                            body: { item },
                          }),
                        )
                      }
                    >{`Mark ${CLEARANCES[item]!.toLowerCase()}`}</Button>
                  </li>
                ))}
                {current.done.map((d) => (
                  <li key={d.item}>
                    {CLEARANCES[d.item]} ✓ <span className="muted">{d.doneBy}</span>
                  </li>
                ))}
              </ul>
              <Button
                disabled={current.remaining.length > 0}
                onClick={() =>
                  void run(() =>
                    apiRequest(session, `/api/v1/staff-exits/${current.id}/complete`, { method: 'POST' }),
                  )
                }
              >
                Complete leaving
              </Button>{' '}
              <Button
                variant="quiet"
                onClick={() =>
                  void run(() =>
                    apiRequest(session, `/api/v1/staff-exits/${current.id}/withdraw`, { method: 'POST' }),
                  )
                }
              >
                Withdraw
              </Button>
            </div>
          )}
        </>
      )}
    </div>
  );
}
