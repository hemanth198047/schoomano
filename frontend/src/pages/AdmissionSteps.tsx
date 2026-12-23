import { useState } from 'react';
import { ApiError, apiRequest } from '../api/client';
import type { AdmissionStep } from '../api/types';
import { useApiSession } from '../app/session';
import { useApiResource } from '../app/useApiResource';
import { Button } from '../components/Button';
import { Field } from '../components/Field';
import { formatDay } from '../lib/format';

const KIND = { ENTRANCE_TEST: 'Entrance test', INTERVIEW: 'Interview' } as const;
const RESULT = { PASS: 'Pass', FAIL: 'Fail', HOLD: 'On hold' } as const;
const message = (e: unknown) => (e instanceof ApiError ? e.detail : 'Something went wrong. Try again.');

/** B161: a toggle that opens an application's entrance tests and interviews. */
export function StepsToggle({
  applicationId,
  childName,
  canManage,
  live,
}: {
  applicationId: string;
  childName: string;
  canManage: boolean;
  live: boolean;
}) {
  const [open, setOpen] = useState(false);
  return (
    <div>
      <Button variant="quiet" onClick={() => setOpen(!open)} aria-expanded={open}>
        {`Tests and interviews for ${childName}`}
      </Button>
      {open && (
        <Steps applicationId={applicationId} childName={childName} canManage={canManage} live={live} />
      )}
    </div>
  );
}

function Steps({
  applicationId,
  childName,
  canManage,
  live,
}: {
  applicationId: string;
  childName: string;
  canManage: boolean;
  live: boolean;
}) {
  const session = useApiSession();
  const [steps, reload] = useApiResource<AdmissionStep[]>(`/api/v1/admissions/${applicationId}/steps`);
  const [kind, setKind] = useState<AdmissionStep['kind']>('ENTRANCE_TEST');
  const [day, setDay] = useState('');
  const [result, setResult] = useState<keyof typeof RESULT>('PASS');
  const [score, setScore] = useState('');
  const [error, setError] = useState<string | null>(null);

  async function run(path: string, body?: unknown) {
    setError(null);
    try {
      await apiRequest(session, path, { method: 'POST', body });
      reload();
    } catch (e) {
      setError(message(e));
    }
  }
  if (steps.status !== 'ready') return <p className="muted">Loading…</p>;
  return (
    <div>
      {steps.data.length === 0 && <p className="muted">Nothing scheduled.</p>}
      <ul className="plain-list" aria-label={`Steps for ${childName}`}>
        {steps.data.map((s) => (
          <li key={s.id}>
            {KIND[s.kind]} on {formatDay(s.scheduledOn)}:{' '}
            {s.status === 'DONE' && s.result
              ? `${RESULT[s.result]}${s.score === null ? '' : `, ${s.score}/100`}`
              : s.status === 'CANCELLED'
                ? 'cancelled'
                : 'scheduled'}
            {canManage && s.status === 'SCHEDULED' && (
              <>
                {' '}
                <Button
                  variant="quiet"
                  onClick={() =>
                    void run(`/api/v1/admission-steps/${s.id}/record`, {
                      result,
                      score: score === '' ? undefined : Number(score),
                    })
                  }
                >
                  {`Record ${KIND[s.kind].toLowerCase()} on ${formatDay(s.scheduledOn)}`}
                </Button>{' '}
                <Button variant="quiet" onClick={() => void run(`/api/v1/admission-steps/${s.id}/cancel`)}>
                  {`Cancel ${KIND[s.kind].toLowerCase()} on ${formatDay(s.scheduledOn)}`}
                </Button>
              </>
            )}
          </li>
        ))}
      </ul>
      {error && <p role="alert">{error}</p>}
      {canManage && (
        <div className="form form--inline" role="group" aria-label={`Result to record for ${childName}`}>
          <Field label="Result">
            {(p) => (
              <select
                {...p}
                value={result}
                onChange={(e) => setResult(e.target.value as keyof typeof RESULT)}
              >
                {Object.entries(RESULT).map(([k, v]) => (
                  <option key={k} value={k}>
                    {v}
                  </option>
                ))}
              </select>
            )}
          </Field>
          <Field label="Score out of 100" hint="Optional">
            {(p) => (
              <input
                {...p}
                type="number"
                min={0}
                max={100}
                value={score}
                onChange={(e) => setScore(e.target.value)}
              />
            )}
          </Field>
        </div>
      )}
      {canManage && live && (
        <div className="form form--inline" role="group" aria-label={`Schedule for ${childName}`}>
          <Field label="Kind of step">
            {(p) => (
              <select {...p} value={kind} onChange={(e) => setKind(e.target.value as AdmissionStep['kind'])}>
                {Object.entries(KIND).map(([k, v]) => (
                  <option key={k} value={k}>
                    {v}
                  </option>
                ))}
              </select>
            )}
          </Field>
          <Field label="Day">
            {(p) => <input {...p} type="date" value={day} onChange={(e) => setDay(e.target.value)} />}
          </Field>
          <Button
            disabled={!day}
            onClick={() => {
              void run(`/api/v1/admissions/${applicationId}/steps`, { kind, scheduledOn: day });
              setDay('');
            }}
          >
            Schedule
          </Button>
        </div>
      )}
    </div>
  );
}
