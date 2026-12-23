import { useState } from 'react';
import { ApiError, apiRequest } from '../api/client';
import type { SupportShare } from '../api/types';
import { useApiSession } from '../app/session';
import { useApiResource } from '../app/useApiResource';
import { Button } from '../components/Button';
import { Field } from '../components/Field';
import { formatDay } from '../lib/format';

const message = (e: unknown) => (e instanceof ApiError ? e.detail : 'Something went wrong. Try again.');

/** B165: what the school has chosen to tell a guardian about their child's support. Shows nothing when there is nothing. */
export function GuardianSupportMessages({ studentId, childName }: { studentId: string; childName: string }) {
  const [list] = useApiResource<SupportShare[]>(`/api/v1/students/${studentId}/support-messages`);
  if (list.status !== 'ready' || list.data.length === 0) return null;
  return (
    <div>
      <p className="child__caps-label">{`Messages from the school about ${childName}`}</p>
      <ul className="plain-list">
        {list.data.map((m) => (
          <li key={m.id}>
            {m.summary} <span className="muted">{formatDay(m.at.slice(0, 10))}</span>
          </li>
        ))}
      </ul>
    </div>
  );
}

/** Staff: write a message for guardians from a case, and withdraw one. The case itself is never shown to them. */
export function CaseShares({ caseId, closed }: { caseId: string; closed: boolean }) {
  const session = useApiSession();
  const [list, reload] = useApiResource<SupportShare[]>(`/api/v1/support-cases/${caseId}/shares`);
  const [text, setText] = useState('');
  const [error, setError] = useState<string | null>(null);
  async function send() {
    setError(null);
    try {
      await apiRequest(session, `/api/v1/support-cases/${caseId}/shares`, {
        method: 'POST',
        body: { summary: text.trim() },
      });
      setText('');
      reload();
    } catch (e) {
      setError(message(e));
    }
  }
  async function withdraw(id: string) {
    setError(null);
    try {
      await apiRequest(session, `/api/v1/support-shares/${id}/withdraw`, { method: 'POST' });
      reload();
    } catch (e) {
      setError(message(e));
    }
  }
  return (
    <div>
      <h4>Messages for guardians</h4>
      <p className="muted">
        Guardians never see the case, its notes or files. They see only the messages written here.
      </p>
      {list.status === 'ready' && Array.isArray(list.data) && (
        <ul className="plain-list" aria-label="Messages for guardians">
          {list.data.map((m) => (
            <li key={m.id}>
              {m.withdrawn ? <s>{m.summary}</s> : m.summary} <span className="muted">{m.by}</span>{' '}
              {!m.withdrawn && (
                <Button variant="quiet" onClick={() => void withdraw(m.id)}>
                  {`Withdraw "${m.summary.slice(0, 20)}"`}
                </Button>
              )}
            </li>
          ))}
        </ul>
      )}
      {error && <p role="alert">{error}</p>}
      {!closed && (
        <div className="form form--inline">
          <Field label="Message for guardians" hint="5 to 1000 characters">
            {(p) => (
              <textarea
                {...p}
                rows={2}
                maxLength={1000}
                value={text}
                onChange={(e) => setText(e.target.value)}
              />
            )}
          </Field>
          <Button disabled={text.trim().length < 5} onClick={() => void send()}>
            Share with guardians
          </Button>
        </div>
      )}
    </div>
  );
}
