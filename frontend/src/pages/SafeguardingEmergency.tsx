import { useState } from 'react';
import { ApiError, apiRequest } from '../api/client';
import type { SafeguardingDetail } from '../api/types';
import { useApiSession } from '../app/session';
import { useApiResource } from '../app/useApiResource';
import { Button } from '../components/Button';
import { Field } from '../components/Field';
import { formatDateTime } from '../lib/format';

const MINUTES = [30, 60, 120, 240];
const message = (e: unknown) => (e instanceof ApiError ? e.detail : 'Something went wrong. Try again.');
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

/**
 * B165: for a real emergency, a member of staff who is not the safeguarding lead states why and opens one report for a short
 * time. The lead and the principal are told, and the use is reviewed under Support and audit.
 */
export function SafeguardingEmergency() {
  const session = useApiSession();
  const [open, setOpen] = useState(false);
  const [ref, setRef] = useState('');
  const [reason, setReason] = useState('');
  const [minutes, setMinutes] = useState(60);
  const [until, setUntil] = useState<string | null>(null);
  const [reportId, setReportId] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const id = ref.trim();

  async function request() {
    setBusy(true);
    setError(null);
    try {
      const grant = await apiRequest<{ expiresAt: string }>(session, '/api/v1/break-glass', {
        method: 'POST',
        body: { resourceType: 'safeguarding_case', resourceId: id, justification: reason.trim(), minutes },
      });
      setUntil(grant.expiresAt);
      setReportId(id);
    } catch (e) {
      setError(message(e));
    } finally {
      setBusy(false);
    }
  }
  return (
    <section aria-labelledby="sg-emergency-h">
      <h2 id="sg-emergency-h">Emergency access to a report</h2>
      <p className="muted">
        Only when the safeguarding lead cannot be reached and a child may be at risk. You must say why, the
        lead and the principal are told, and every use is reviewed.
      </p>
      {!open && (
        <Button variant="quiet" onClick={() => setOpen(true)}>
          Open a report in an emergency
        </Button>
      )}
      {open && !until && (
        <form
          className="form"
          onSubmit={(e) => {
            e.preventDefault();
            void request();
          }}
        >
          <Field label="Report reference" hint="From the receipt or the lead" required>
            {(p) => <input {...p} value={ref} onChange={(e) => setRef(e.target.value)} />}
          </Field>
          <Field
            label="Why do you need it?"
            hint="At least 20 characters. The principal will read this."
            required
          >
            {(p) => <textarea {...p} rows={3} value={reason} onChange={(e) => setReason(e.target.value)} />}
          </Field>
          <Field label="For how long?">
            {(p) => (
              <select {...p} value={minutes} onChange={(e) => setMinutes(Number(e.target.value))}>
                {MINUTES.map((m) => (
                  <option key={m} value={m}>
                    {m < 60 ? `${m} minutes` : `${m / 60} ${m === 60 ? 'hour' : 'hours'}`}
                  </option>
                ))}
              </select>
            )}
          </Field>
          {error && <p role="alert">{error}</p>}
          <p className="form__actions">
            <Button
              type="submit"
              variant="primary"
              busy={busy}
              disabled={!UUID.test(id) || reason.trim().length < 20}
            >
              Open the report in an emergency
            </Button>
          </p>
        </form>
      )}
      {until && (
        <>
          <p role="status">
            Emergency access granted until {formatDateTime(until)}. The lead and principal have been told.
          </p>
          <Report id={reportId} />
        </>
      )}
    </section>
  );
}

function Report({ id }: { id: string }) {
  const [report] = useApiResource<SafeguardingDetail>(`/api/v1/safeguarding-reports/${id}`);
  if (report.status === 'loading') return <p className="muted">Opening…</p>;
  if (report.status === 'error') return <p role="alert">{message(report.error)}</p>;
  const r = report.data;
  return (
    <div>
      <h3>{`Report about ${r.summary.studentName}`}</h3>
      <p>
        {r.summary.category.toLowerCase()}, {r.summary.severity.toLowerCase()},{' '}
        {r.summary.status.toLowerCase()}. Reported by {r.reportedBy}.
      </p>
      <p>{r.description}</p>
    </div>
  );
}
