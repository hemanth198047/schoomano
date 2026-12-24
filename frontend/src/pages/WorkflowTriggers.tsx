import { useState } from 'react';
import { ApiError, apiRequest } from '../api/client';
import type { WorkflowChain, WorkflowTrigger } from '../api/types';
import { useApiSession } from '../app/session';
import { useApiResource } from '../app/useApiResource';
import { Button } from '../components/Button';
import { Field } from '../components/Field';

const message = (e: unknown) => (e instanceof ApiError ? e.detail : 'Something went wrong. Try again.');
const EVENTS = {
  COMPLIANCE_OVERDUE: 'a compliance item is overdue',
  INVOICE_OVERDUE: 'an invoice is overdue',
} as const;

/** M26 triggers: open an approval request automatically when something becomes overdue. One request per item. */
export function WorkflowTriggers({ campusId, chains }: { campusId: string; chains: WorkflowChain[] }) {
  const session = useApiSession();
  const base = `/api/v1/campuses/${campusId}/workflow-triggers`;
  const [triggers, reload] = useApiResource<WorkflowTrigger[]>(base);
  const [event, setEvent] = useState<WorkflowTrigger['event']>('COMPLIANCE_OVERDUE');
  const [chainKey, setChainKey] = useState('');
  const [days, setDays] = useState('0');
  const [error, setError] = useState<string | null>(null);
  const nameOf = (key: string) => chains.find((c) => c.chainKey === key)?.name ?? key;
  const list = triggers.status === 'ready' && Array.isArray(triggers.data) ? triggers.data : [];
  const chosen = chainKey || chains[0]?.chainKey || '';
  if (chains.length < 1) return null;

  async function post(path: string, body: unknown) {
    setError(null);
    try {
      await apiRequest(session, path, { method: 'POST', body });
      reload();
    } catch (e) {
      setError(message(e));
    }
  }
  return (
    <section aria-labelledby="triggers-h">
      <h2 id="triggers-h">Automatic requests</h2>
      <p className="muted">
        Open an approval request by itself when something becomes overdue. The request is opened for you, once
        for each item, so you cannot decide it yourself.
      </p>
      {list.length > 0 && (
        <ul className="plain-list">
          {list.map((t) => (
            <li key={t.id}>
              When {EVENTS[t.event]}
              {t.event === 'INVOICE_OVERDUE'
                ? ` by ${t.afterDays} days`
                : t.afterDays > 0
                  ? ` by ${t.afterDays} days`
                  : ''}
              , ask {nameOf(t.chainKey)}{' '}
              <Button
                variant="quiet"
                onClick={() => void post(`/api/v1/workflow-triggers/${t.id}/retire`, {})}
              >
                {`Stop asking ${nameOf(t.chainKey)} when ${EVENTS[t.event]}`}
              </Button>
            </li>
          ))}
        </ul>
      )}
      <div className="form form--inline">
        <Field label="When">
          {(p) => (
            <select
              {...p}
              value={event}
              onChange={(e) => setEvent(e.target.value as WorkflowTrigger['event'])}
            >
              <option value="COMPLIANCE_OVERDUE">a compliance item is overdue</option>
              <option value="INVOICE_OVERDUE">an invoice is overdue</option>
            </select>
          )}
        </Field>
        <Field label="by at least (days)">
          {(p) => <input {...p} inputMode="numeric" value={days} onChange={(e) => setDays(e.target.value)} />}
        </Field>
        <Field label="ask">
          {(p) => (
            <select {...p} value={chosen} onChange={(e) => setChainKey(e.target.value)}>
              {chains.map((c) => (
                <option key={c.id} value={c.chainKey}>
                  {c.name}
                </option>
              ))}
            </select>
          )}
        </Field>
        <Button
          variant="secondary"
          disabled={!(Number(days) >= 0 && Number(days) <= 365) || !chosen}
          onClick={() => void post(base, { event, chainKey: chosen, afterDays: Math.round(Number(days)) })}
        >
          Add automatic request
        </Button>
      </div>
      {error && <p role="alert">{error}</p>}
    </section>
  );
}
