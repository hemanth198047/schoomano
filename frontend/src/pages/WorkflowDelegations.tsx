import { useState } from 'react';
import { ApiError, apiRequest } from '../api/client';
import type { StaffMember, WorkflowDelegation } from '../api/types';
import { useApiSession } from '../app/session';
import { Button } from '../components/Button';
import { Field } from '../components/Field';
import { formatDateTime } from '../lib/format';

const message = (e: unknown) => (e instanceof ApiError ? e.detail : 'Something went wrong. Try again.');

/** M26: hand an approval role to a colleague for a few days, and end it early. People standing in for someone see theirs too. */
export function WorkflowDelegations({
  campusId,
  list,
  staff,
  myRoles,
  onChanged,
}: {
  campusId: string;
  list: WorkflowDelegation[];
  staff: StaffMember[];
  myRoles: string[];
  onChanged: () => void;
}) {
  const session = useApiSession();
  const [roleKey, setRoleKey] = useState(myRoles[0] ?? '');
  const [delegateId, setDelegateId] = useState('');
  const [days, setDays] = useState('7');
  const [reason, setReason] = useState('');
  const [problem, setProblem] = useState<string | null>(null);
  const count = Number(days);

  async function give() {
    setProblem(null);
    try {
      await apiRequest(session, `/api/v1/campuses/${campusId}/workflow-delegations`, {
        method: 'POST',
        body: {
          delegateId,
          roleKey,
          endsAt: new Date(new Date().getTime() + count * 86_400_000).toISOString(),
          reason: reason.trim() || null,
        },
      });
      setDelegateId('');
      setReason('');
      onChanged();
    } catch (e) {
      setProblem(message(e));
    }
  }

  async function end(id: string) {
    setProblem(null);
    try {
      await apiRequest(session, `/api/v1/workflow-delegations/${id}/end`, { method: 'POST', body: {} });
      onChanged();
    } catch (e) {
      setProblem(message(e));
    }
  }

  return (
    <section aria-labelledby="deleg-h">
      <h2 id="deleg-h">Standing in</h2>
      {list.length === 0 ? (
        <p className="muted">Nobody is standing in for you, and you are not standing in for anyone.</p>
      ) : (
        <ul className="plain-list">
          {list.map((d) => (
            <li key={d.id}>
              {d.forMe ? (
                <>
                  You stand in for <strong>{d.delegator}</strong> as {d.roleKey}
                </>
              ) : (
                <>
                  <strong>{d.delegate}</strong> stands in for you as {d.roleKey}
                </>
              )}{' '}
              <span className="muted">
                until {formatDateTime(d.endsAt)}
                {d.reason ? `, ${d.reason}` : ''}
              </span>{' '}
              {d.mineToEnd && (
                <Button variant="quiet" onClick={() => void end(d.id)}>
                  {`End the delegation to ${d.delegate}`}
                </Button>
              )}
            </li>
          ))}
        </ul>
      )}
      {myRoles.length > 0 && (
        <div className="form">
          <Field label="Role to hand over">
            {(p) => (
              <select {...p} value={roleKey} onChange={(e) => setRoleKey(e.target.value)}>
                {myRoles.map((r) => (
                  <option key={r} value={r}>
                    {r}
                  </option>
                ))}
              </select>
            )}
          </Field>
          <Field label="Colleague">
            {(p) => (
              <select {...p} value={delegateId} onChange={(e) => setDelegateId(e.target.value)}>
                <option value="">Choose a colleague</option>
                {staff
                  .filter((s) => s.status === 'ACTIVE')
                  .map((s) => (
                    <option key={s.personId} value={s.personId}>
                      {s.name}
                    </option>
                  ))}
              </select>
            )}
          </Field>
          <Field label="For how many days" hint="1 to 60">
            {(p) => (
              <input
                {...p}
                type="number"
                min={1}
                max={60}
                value={days}
                onChange={(e) => setDays(e.target.value)}
              />
            )}
          </Field>
          <Field label="Reason (optional)">
            {(p) => <input {...p} value={reason} onChange={(e) => setReason(e.target.value)} />}
          </Field>
          <Button
            disabled={!roleKey || !delegateId || !(count >= 1 && count <= 60)}
            onClick={() => void give()}
          >
            Hand over for now
          </Button>
        </div>
      )}
      {problem && <p role="alert">{problem}</p>}
    </section>
  );
}
