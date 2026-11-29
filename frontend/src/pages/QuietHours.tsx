import { useState, type FormEvent } from 'react';
import { ApiError, apiRequest } from '../api/client';
import { useApiSession } from '../app/session';
import { useApiResource } from '../app/useApiResource';
import { Button } from '../components/Button';
import { Field } from '../components/Field';
import { ErrorState, LoadingState } from '../components/States';

interface Window {
  from: string;
  to: string;
  custom: boolean;
}

/** The school group's quiet hours: no SMS is sent between these times (India time). Group administrators only. */
export function QuietHours() {
  const session = useApiSession();
  const [current, reload] = useApiResource<Window>('/api/v1/notices/quiet-hours');
  const [draft, setDraft] = useState<{ from: string; to: string } | null>(null);
  const [message, setMessage] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const saved = current.status === 'ready' ? current.data : { from: '21:00', to: '07:00' };
  const from = draft?.from ?? saved.from;
  const to = draft?.to ?? saved.to;
  const setFrom = (v: string) => setDraft({ from: v, to });
  const setTo = (v: string) => setDraft({ from, to: v });

  async function save(e: FormEvent) {
    e.preventDefault();
    if (from === to) return setError('The start and the end must be different times.');
    setBusy(true);
    setError(null);
    setMessage(null);
    try {
      await apiRequest(session, '/api/v1/notices/quiet-hours', { method: 'PUT', body: { from, to } });
      setMessage('Saved. Messages already waiting keep the time they were given.');
      setDraft(null);
      reload();
    } catch (x) {
      setError(x instanceof ApiError ? x.detail : 'Something went wrong.');
    } finally {
      setBusy(false);
    }
  }

  if (current.status === 'loading') return <LoadingState label="Loading quiet hours" />;
  if (current.status === 'error') return <ErrorState error={current.error} onRetry={reload} />;
  return (
    <section aria-labelledby="quiet-h">
      <h2 id="quiet-h">Quiet hours</h2>
      <p className="muted">No text messages are sent between these times. In-app notices are not held.</p>
      <form className="form" onSubmit={save} noValidate>
        <Field label="Quiet from">
          {(p) => <input {...p} type="time" value={from} onChange={(e) => setFrom(e.target.value)} />}
        </Field>
        <Field label="Quiet until">
          {(p) => <input {...p} type="time" value={to} onChange={(e) => setTo(e.target.value)} />}
        </Field>
        {error && <p role="alert">{error}</p>}
        {message && <p role="status">{message}</p>}
        <div className="form__actions">
          <Button type="submit" variant="primary" busy={busy}>
            Save quiet hours
          </Button>
        </div>
      </form>
    </section>
  );
}
