import { useState } from 'react';
import { ApiError, apiRequest } from '../api/client';
import type { AdmissionFollowUp } from '../api/types';
import { useApiSession } from '../app/session';
import { useApiResource } from '../app/useApiResource';
import { Button } from '../components/Button';
import { Field } from '../components/Field';
import { StatusBadge } from '../components/StatusBadge';
import { formatDay } from '../lib/format';

const message = (e: unknown) => (e instanceof ApiError ? e.detail : 'Something went wrong. Try again.');

/** Open follow-ups for live applications, the earliest due first. */
export function FollowUps({ yearId, canManage }: { yearId: string; canManage: boolean }) {
  const [list, reload] = useApiResource<AdmissionFollowUp[]>(
    `/api/v1/academic-years/${yearId}/admission-follow-ups`,
  );
  if (list.status !== 'ready' || list.data.length === 0) return null;
  return (
    <section aria-labelledby="fu-h">
      <h2 id="fu-h">Follow-ups</h2>
      <ul className="plain-list">
        {list.data.map((f) => (
          <Item key={f.id} item={f} canManage={canManage} onChanged={reload} />
        ))}
      </ul>
    </section>
  );
}

function Item({
  item: f,
  canManage,
  onChanged,
}: {
  item: AdmissionFollowUp;
  canManage: boolean;
  onChanged: () => void;
}) {
  const session = useApiSession();
  const [outcome, setOutcome] = useState('');
  const [error, setError] = useState<string | null>(null);
  async function act(path: string, body?: unknown) {
    setError(null);
    try {
      await apiRequest(session, `/api/v1/admission-follow-ups/${f.id}/${path}`, { method: 'POST', body });
      onChanged();
    } catch (e) {
      setError(message(e));
    }
  }
  return (
    <li>
      <p>
        <strong>{f.action}</strong>: {f.childName} ({f.guardianName}, {f.guardianMobile}){' '}
        <span className="muted">due {formatDay(f.dueOn)}</span>{' '}
        {f.overdue && <StatusBadge tone="warning">Overdue</StatusBadge>}
      </p>
      {canManage && (
        <div className="form form--inline">
          <Field label={`What came of it: ${f.childName}`}>
            {(p) => (
              <input {...p} value={outcome} maxLength={500} onChange={(e) => setOutcome(e.target.value)} />
            )}
          </Field>
          <Button
            disabled={outcome.trim().length < 3}
            onClick={() => void act('done', { outcome: outcome.trim() })}
          >
            {`Mark done: ${f.childName}`}
          </Button>
          <Button
            variant="quiet"
            onClick={() => void act('cancel')}
          >{`Cancel follow-up: ${f.childName}`}</Button>
        </div>
      )}
      {error && <p role="alert">{error}</p>}
    </li>
  );
}

/** Schedule a call or visit for one application. */
export function AddFollowUp({
  applicationId,
  childName,
  onAdded,
}: {
  applicationId: string;
  childName: string;
  onAdded: () => void;
}) {
  const session = useApiSession();
  const [due, setDue] = useState('');
  const [action, setAction] = useState('');
  const [error, setError] = useState<string | null>(null);
  async function save() {
    setError(null);
    try {
      await apiRequest(session, `/api/v1/admissions/${applicationId}/follow-ups`, {
        method: 'POST',
        body: { dueOn: due, action: action.trim() },
      });
      setDue('');
      setAction('');
      onAdded();
    } catch (e) {
      setError(message(e));
    }
  }
  return (
    <div className="form form--inline">
      <Field label={`Follow up with ${childName}'s family`}>
        {(p) => <input {...p} value={action} maxLength={200} onChange={(e) => setAction(e.target.value)} />}
      </Field>
      <Field label={`Due on for ${childName}`}>
        {(p) => <input {...p} type="date" value={due} onChange={(e) => setDue(e.target.value)} />}
      </Field>
      <Button variant="quiet" disabled={!due || action.trim().length < 3} onClick={() => void save()}>
        {`Schedule follow-up for ${childName}`}
      </Button>
      {error && <p role="alert">{error}</p>}
    </div>
  );
}
