import { useState } from 'react';
import { ApiError, apiRequest } from '../api/client';
import type { StaffMember, TransportDocument, Vehicle } from '../api/types';
import { useApiSession } from '../app/session';
import { useApiResource } from '../app/useApiResource';
import { Button } from '../components/Button';
import { Field } from '../components/Field';
import { EmptyState, ErrorState, LoadingState } from '../components/States';

const message = (e: unknown) => (e instanceof ApiError ? e.detail : 'Something went wrong. Try again.');
const VEHICLE_KINDS = ['INSURANCE', 'FITNESS', 'PUC', 'PERMIT', 'OTHER'];
const DRIVER_KINDS = ['LICENCE', 'BADGE', 'OTHER'];
const STATE: Record<TransportDocument['state'], string> = {
  EXPIRED: 'Expired',
  EXPIRING: 'Expires soon',
  VALID: 'Valid',
};

/** M17 papers of vehicles and drivers: what is current, and what has run out or soon will. */
export function TransportDocuments({ campusId, vehicles }: { campusId: string; vehicles: Vehicle[] }) {
  const session = useApiSession();
  const [docs, reload] = useApiResource<TransportDocument[]>(
    `/api/v1/campuses/${campusId}/transport-documents`,
  );
  const [who, setWho] = useState<'VEHICLE' | 'DRIVER'>('VEHICLE');
  const [staff] = useApiResource<StaffMember[]>(
    who === 'DRIVER' ? `/api/v1/campuses/${campusId}/staff` : null,
  );
  const [subjectId, setSubjectId] = useState('');
  const [kind, setKind] = useState('INSURANCE');
  const [reference, setReference] = useState('');
  const [validUntil, setValidUntil] = useState('');
  const [error, setError] = useState<string | null>(null);

  async function save() {
    setError(null);
    const path =
      who === 'VEHICLE'
        ? `/api/v1/vehicles/${subjectId}/documents`
        : `/api/v1/campuses/${campusId}/driver-documents`;
    const body =
      who === 'VEHICLE'
        ? { kind, reference, validUntil }
        : { personId: subjectId, kind, reference, validUntil };
    try {
      await apiRequest(session, path, { method: 'POST', body });
      setReference('');
      setValidUntil('');
      reload();
    } catch (e) {
      setError(message(e));
    }
  }

  return (
    <section aria-labelledby="tdoc-h">
      <h2 id="tdoc-h">Vehicle and driver papers</h2>
      {docs.status === 'loading' && <LoadingState label="Loading papers" />}
      {docs.status === 'error' && <ErrorState error={docs.error} onRetry={reload} />}
      {docs.status === 'ready' &&
        (docs.data.length === 0 ? (
          <EmptyState title="No papers recorded yet" />
        ) : (
          <ul className="plain-list" aria-label="Papers">
            {docs.data.map((d) => (
              <li key={d.id}>
                <strong>{d.subject}</strong> {d.kind.toLowerCase()} {d.reference}, valid until {d.validUntil}{' '}
                <span className={d.state === 'VALID' ? 'muted' : undefined}>{STATE[d.state]}</span>
              </li>
            ))}
          </ul>
        ))}
      <div className="form">
        <Field label="Paper for">
          {(p) => (
            <select
              {...p}
              value={who}
              onChange={(e) => {
                const next = e.target.value as 'VEHICLE' | 'DRIVER';
                setWho(next);
                setSubjectId('');
                setKind(next === 'VEHICLE' ? 'INSURANCE' : 'LICENCE');
              }}
            >
              <option value="VEHICLE">A vehicle</option>
              <option value="DRIVER">A driver</option>
            </select>
          )}
        </Field>
        <Field label={who === 'VEHICLE' ? 'Which vehicle' : 'Which driver'}>
          {(p) => (
            <select {...p} value={subjectId} onChange={(e) => setSubjectId(e.target.value)}>
              <option value="">Choose</option>
              {who === 'VEHICLE'
                ? vehicles.map((v) => (
                    <option key={v.id} value={v.id}>
                      {v.registration}
                    </option>
                  ))
                : staff.status === 'ready' &&
                  staff.data.map((s) => (
                    <option key={s.personId} value={s.personId}>
                      {s.name}
                    </option>
                  ))}
            </select>
          )}
        </Field>
        <Field label="Kind of paper">
          {(p) => (
            <select {...p} value={kind} onChange={(e) => setKind(e.target.value)}>
              {(who === 'VEHICLE' ? VEHICLE_KINDS : DRIVER_KINDS).map((k) => (
                <option key={k} value={k}>
                  {k.toLowerCase()}
                </option>
              ))}
            </select>
          )}
        </Field>
        <Field label="Number or reference">
          {(p) => <input {...p} value={reference} onChange={(e) => setReference(e.target.value)} />}
        </Field>
        <Field label="Valid until">
          {(p) => (
            <input {...p} type="date" value={validUntil} onChange={(e) => setValidUntil(e.target.value)} />
          )}
        </Field>
        {error && <p role="alert">{error}</p>}
        <Button
          disabled={!subjectId || reference.trim().length < 2 || !validUntil}
          onClick={() => void save()}
        >
          Save paper
        </Button>
      </div>
    </section>
  );
}
