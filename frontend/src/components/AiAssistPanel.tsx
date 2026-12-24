import { useState } from 'react';
import { ApiError, apiRequest } from '../api/client';
import type { AiStatus, AiSuggestion } from '../api/types';
import { useApiSession } from '../app/session';
import { useApiResource } from '../app/useApiResource';
import { Button } from './Button';
import { Field } from './Field';

const KINDS = {
  NOTICE_DRAFT: 'Draft a notice from my points',
  COMMENT_DRAFT: 'Draft a report comment from my notes',
  SHORTEN: 'Shorten this text',
} as const;

/**
 * The optional assistant. It shows nothing at all unless the school has switched it on and a service is connected, so no screen
 * depends on it. It sends only the text typed here, and a draft is never applied for the person: they copy it or discard it.
 */
export function AiAssistPanel({ onUse }: { onUse?: (text: string) => void }) {
  const session = useApiSession();
  const [status] = useApiResource<AiStatus>('/api/v1/ai/status');
  const [kind, setKind] = useState<keyof typeof KINDS>('NOTICE_DRAFT');
  const [text, setText] = useState('');
  const [draft, setDraft] = useState<AiSuggestion | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  if (status.status !== 'ready' || !status.data.enabled || !status.data.providerConnected) {
    return null;
  }
  async function ask() {
    setError(null);
    setBusy(true);
    try {
      setDraft(
        await apiRequest<AiSuggestion>(session, '/api/v1/ai/suggestions', {
          method: 'POST',
          body: { kind, text: text.trim() },
        }),
      );
    } catch (e) {
      setError(e instanceof ApiError ? e.detail : 'Something went wrong. Try again.');
    } finally {
      setBusy(false);
    }
  }
  async function decide(verb: 'accept' | 'discard') {
    if (!draft) return;
    setError(null);
    try {
      await apiRequest(session, `/api/v1/ai/suggestions/${draft.id}/${verb}`, { method: 'POST' });
      if (verb === 'accept') {
        onUse?.(draft.output);
        try {
          await navigator.clipboard.writeText(draft.output);
        } catch {
          // copying is a convenience; the draft stays on screen until the person closes it
        }
      }
      setDraft(null);
      if (verb === 'accept') setText('');
    } catch (e) {
      setError(e instanceof ApiError ? e.detail : 'Something went wrong. Try again.');
    }
  }
  return (
    <section aria-labelledby="ai-h">
      <h2 id="ai-h">Writing help</h2>
      <p>
        The assistant sees only what you type below, never a child's record. Read every draft before you use
        it.
      </p>
      <div className="form">
        <Field label="What do you need">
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
        <Field label="Your points or text">
          {(p) => (
            <textarea
              {...p}
              rows={4}
              maxLength={4000}
              value={text}
              onChange={(e) => setText(e.target.value)}
            />
          )}
        </Field>
      </div>
      {error && (
        <p className="notice" role="alert">
          {error}
        </p>
      )}
      <p className="form__actions">
        <Button disabled={busy || text.trim().length < 3} onClick={() => void ask()}>
          Get a draft
        </Button>
      </p>
      {draft && (
        <div>
          <h3>Draft</h3>
          <p style={{ whiteSpace: 'pre-wrap' }}>{draft.output}</p>
          <p className="form__actions">
            <Button variant="primary" onClick={() => void decide('accept')}>
              Copy this draft
            </Button>{' '}
            <Button variant="quiet" onClick={() => void decide('discard')}>
              Discard
            </Button>
          </p>
        </div>
      )}
    </section>
  );
}
