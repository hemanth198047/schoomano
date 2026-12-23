import { useState } from 'react';
import { ApiError, apiRequest } from '../api/client';
import type { GuardianDecision } from '../api/types';
import { useApiSession } from '../app/session';
import { Button } from '../components/Button';
import { Field } from '../components/Field';
import { StatusBadge } from '../components/StatusBadge';
import { formatDay } from '../lib/format';

const message = (e: unknown) => (e instanceof ApiError ? e.detail : 'Something went wrong. Try again.');

/** B175: whether the child's guardians were told. A high or immediate concern cannot be closed without one. */
export function GuardianDecisions({
  id,
  decisions,
  closed,
  severe,
  onSaved,
}: {
  id: string;
  decisions: GuardianDecision[];
  closed: boolean;
  severe: boolean;
  onSaved: () => void;
}) {
  const session = useApiSession();
  const [decision, setDecision] = useState<'INFORMED' | 'WITHHELD'>('INFORMED');
  const [reason, setReason] = useState('');
  const [reviewOn, setReviewOn] = useState('');
  const [error, setError] = useState<string | null>(null);
  const held = decision === 'WITHHELD';
  const ready = !held || (reason.trim().length >= 10 && reviewOn !== '');

  async function save() {
    setError(null);
    try {
      await apiRequest(session, `/api/v1/safeguarding-reports/${id}/guardian-decisions`, {
        method: 'POST',
        body: { decision, reason: reason.trim() || undefined, reviewOn: held ? reviewOn : undefined },
      });
      setReason('');
      setReviewOn('');
      onSaved();
    } catch (e) {
      setError(message(e));
    }
  }
  return (
    <div>
      <h3>Telling the guardians</h3>
      {decisions.length === 0 ? (
        <p className="muted">
          No decision recorded yet.{severe && !closed ? ' One is needed before this can be closed.' : ''}
        </p>
      ) : (
        <ul className="plain-list" aria-label="Decisions about telling guardians">
          {decisions.map((d) => (
            <li key={d.at}>
              {d.decision === 'INFORMED' ? (
                <StatusBadge tone="success">Guardians told</StatusBadge>
              ) : (
                <StatusBadge tone="warning">Held back</StatusBadge>
              )}{' '}
              {d.reason}
              {d.reviewOn ? ` Look again on ${formatDay(d.reviewOn)}.` : ''}{' '}
              {d.reviewOverdue && <StatusBadge tone="danger">Review is due</StatusBadge>}
              <span className="muted">
                {' '}
                {d.by}, {d.at.slice(0, 10)}
              </span>
            </li>
          ))}
        </ul>
      )}
      {!closed && (
        <div className="form" role="group" aria-label="Record a decision about telling guardians">
          <Field label="Decision">
            {(p) => (
              <select
                {...p}
                value={decision}
                onChange={(e) => setDecision(e.target.value as 'INFORMED' | 'WITHHELD')}
              >
                <option value="INFORMED">The guardians have been told</option>
                <option value="WITHHELD">Telling them is held back</option>
              </select>
            )}
          </Field>
          <Field label="Reason" hint={held ? 'Required, at least 10 characters.' : 'Optional.'}>
            {(p) => (
              <input {...p} value={reason} maxLength={1000} onChange={(e) => setReason(e.target.value)} />
            )}
          </Field>
          {held && (
            <Field label="Look at this again on" hint="Within the next 90 days.">
              {(p) => (
                <input {...p} type="date" value={reviewOn} onChange={(e) => setReviewOn(e.target.value)} />
              )}
            </Field>
          )}
          <Button variant="quiet" disabled={!ready} onClick={() => void save()}>
            Record decision
          </Button>
          {error && <p role="alert">{error}</p>}
        </div>
      )}
    </div>
  );
}
