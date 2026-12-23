import { useState } from 'react';
import { ApiError, apiRequest } from '../api/client';
import { useApiSession } from '../app/session';
import { useApiResource } from '../app/useApiResource';
import { ErrorState, LoadingState } from '../components/States';

/** B154: a parent chooses whether ordinary announcements also come as text messages. The notice in the app always comes. */
export function NoticePreferences() {
  const session = useApiSession();
  const [pref, reload] = useApiResource<{ smsAnnouncements: boolean }>('/api/v1/notices/preferences');
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  async function change(value: boolean) {
    setBusy(true);
    setError(null);
    try {
      await apiRequest(session, '/api/v1/notices/preferences', {
        method: 'PUT',
        body: { smsAnnouncements: value },
      });
      reload();
    } catch (x) {
      setError(x instanceof ApiError ? x.detail : 'Something went wrong.');
    } finally {
      setBusy(false);
    }
  }

  if (pref.status === 'loading') return <LoadingState label="Loading your notice choices" />;
  if (pref.status === 'error') return <ErrorState error={pref.error} onRetry={reload} />;
  return (
    <section aria-labelledby="pref-h">
      <h2 id="pref-h">How you hear from the school</h2>
      <p>
        <label>
          <input
            type="checkbox"
            checked={pref.data.smsAnnouncements}
            disabled={busy}
            onChange={(e) => void change(e.target.checked)}
          />{' '}
          Also send school announcements as text messages
        </label>
      </p>
      <p className="muted">
        Every notice always appears here in the app. Absence alerts, safety messages and approvals are always
        sent by text as well.
      </p>
      {error && (
        <p className="notice" role="alert">
          {error}
        </p>
      )}
    </section>
  );
}
