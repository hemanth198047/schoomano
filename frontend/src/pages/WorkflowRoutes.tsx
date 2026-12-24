import { useState } from 'react';
import { ApiError, apiRequest } from '../api/client';
import type { WorkflowChain, WorkflowRoute } from '../api/types';
import { useApiSession } from '../app/session';
import { useApiResource } from '../app/useApiResource';
import { Button } from '../components/Button';
import { Field } from '../components/Field';
import { formatPaise } from '../lib/format';

const message = (e: unknown) => (e instanceof ApiError ? e.detail : 'Something went wrong. Try again.');

/** M26: "a request for this much or more goes down a different chain". Applied when the request is sent. */
export function WorkflowRoutes({ campusId, chains }: { campusId: string; chains: WorkflowChain[] }) {
  const session = useApiSession();
  const base = `/api/v1/campuses/${campusId}/workflow-routes`;
  const [routes, reload] = useApiResource<WorkflowRoute[]>(base);
  const [from, setFrom] = useState('');
  const [to, setTo] = useState('');
  const [amount, setAmount] = useState('');
  const [role, setRole] = useState('');
  const [error, setError] = useState<string | null>(null);
  const nameOf = (key: string) => chains.find((c) => c.chainKey === key)?.name ?? key;
  const list = routes.status === 'ready' && Array.isArray(routes.data) ? routes.data : [];
  const fromKey = from || chains[0]?.chainKey || '';
  const toKey = to || chains.find((c) => c.chainKey !== fromKey)?.chainKey || '';
  if (chains.length < 2) return null;

  async function post(path: string, body: unknown) {
    setError(null);
    try {
      await apiRequest(session, path, { method: 'POST', body });
      setAmount('');
      setRole('');
      reload();
    } catch (e) {
      setError(message(e));
    }
  }
  return (
    <section aria-labelledby="routes-h">
      <h2 id="routes-h">Larger requests</h2>
      <p className="muted">
        Send requests of a set size or more down a stricter chain. The rule applies when the request is sent.
      </p>
      {list.length > 0 && (
        <ul className="plain-list">
          {list.map((r) => (
            <li key={r.id}>
              {nameOf(r.fromChainKey)}: {formatPaise(r.minAmountPaise)} or more
              {r.requesterRoleKey ? ` from ${r.requesterRoleKey}` : ''} goes to {nameOf(r.toChainKey)}{' '}
              <Button variant="quiet" onClick={() => void post(`/api/v1/workflow-routes/${r.id}/retire`, {})}>
                {`Retire rule for ${nameOf(r.fromChainKey)} at ${formatPaise(r.minAmountPaise)}`}
              </Button>
            </li>
          ))}
        </ul>
      )}
      <div className="form form--inline">
        <Field label="When a request is on">
          {(p) => (
            <select {...p} value={fromKey} onChange={(e) => setFrom(e.target.value)}>
              {chains.map((c) => (
                <option key={c.id} value={c.chainKey}>
                  {c.name}
                </option>
              ))}
            </select>
          )}
        </Field>
        <Field label="and the amount reaches (rupees)">
          {(p) => (
            <input {...p} inputMode="decimal" value={amount} onChange={(e) => setAmount(e.target.value)} />
          )}
        </Field>
        <Field label="only from people with the role (optional)">
          {(p) => (
            <input {...p} value={role} onChange={(e) => setRole(e.target.value)} placeholder="teacher" />
          )}
        </Field>
        <Field label="send it down">
          {(p) => (
            <select {...p} value={toKey} onChange={(e) => setTo(e.target.value)}>
              {chains
                .filter((c) => c.chainKey !== fromKey)
                .map((c) => (
                  <option key={c.id} value={c.chainKey}>
                    {c.name}
                  </option>
                ))}
            </select>
          )}
        </Field>
        <Button
          variant="secondary"
          disabled={!(Number(amount) > 0) || !toKey}
          onClick={() =>
            void post(base, {
              fromChainKey: fromKey,
              toChainKey: toKey,
              minAmountPaise: Math.round(Number(amount) * 100),
              requesterRoleKey: role.trim() === '' ? null : role.trim().toLowerCase(),
            })
          }
        >
          Add rule
        </Button>
      </div>
      {error && <p role="alert">{error}</p>}
    </section>
  );
}
