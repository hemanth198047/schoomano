import { useState } from 'react';
import { ApiError, apiRequest } from '../api/client';
import type { TransportIncident, TransportRoute } from '../api/types';
import { useApiSession } from '../app/session';
import { useApiResource } from '../app/useApiResource';
import { Button } from '../components/Button';
import { Field } from '../components/Field';
import { EmptyState, ErrorState, LoadingState } from '../components/States';

const message = (e: unknown) => (e instanceof ApiError ? e.detail : 'Something went wrong. Try again.');
const KINDS: Record<TransportIncident['kind'], string> = {
  DELAY: 'Delay',
  BREAKDOWN: 'Breakdown',
  ACCIDENT: 'Accident',
  BEHAVIOUR: 'Behaviour',
  OTHER: 'Other',
};

/** M17 incident log: the attendant records what happened on a route; the office closes it and may tell the guardians once. */
export function TransportIncidents({
  campusId,
  routes,
  canLook,
  canClose,
}: {
  campusId: string;
  routes: TransportRoute[];
  canLook: boolean;
  canClose: boolean;
}) {
  const [incidents, reload] = useApiResource<TransportIncident[]>(
    canLook ? `/api/v1/campuses/${campusId}/incidents` : null,
  );
  return (
    <section aria-labelledby="incident-h">
      <h2 id="incident-h">Incidents</h2>
      {canLook && incidents.status === 'loading' && <LoadingState label="Loading incidents" />}
      {canLook && incidents.status === 'error' && <ErrorState error={incidents.error} onRetry={reload} />}
      {canLook &&
        incidents.status === 'ready' &&
        (incidents.data.length === 0 ? (
          <EmptyState title="No incidents recorded" />
        ) : (
          <ul className="plain-list">
            {incidents.data.map((i) => (
              <Row key={i.id} incident={i} canClose={canClose} onChanged={reload} />
            ))}
          </ul>
        ))}
      <Report routes={routes} onSaved={reload} />
    </section>
  );
}

function Row({
  incident: i,
  canClose,
  onChanged,
}: {
  incident: TransportIncident;
  canClose: boolean;
  onChanged: () => void;
}) {
  const session = useApiSession();
  const [note, setNote] = useState('');
  const [error, setError] = useState<string | null>(null);
  const act = async (path: string, body?: unknown) => {
    setError(null);
    try {
      await apiRequest(session, `/api/v1/incidents/${i.id}/${path}`, { method: 'POST', body });
      onChanged();
    } catch (e) {
      setError(message(e));
    }
  };
  return (
    <li>
      <p>
        <strong>
          {KINDS[i.kind]}
          {i.severity === 'MAJOR' ? ' (major)' : ''} on {i.route}
        </strong>{' '}
        <span className="muted">
          {new Date(i.occurredAt).toLocaleString('en-IN', { dateStyle: 'medium', timeStyle: 'short' })}, by{' '}
          {i.reportedBy}
        </span>
      </p>
      <p>{i.description}</p>
      {i.status === 'RESOLVED' && (
        <p>
          Closed by {i.resolvedBy}: {i.resolution}
        </p>
      )}
      {i.notifiedAt && <p className="muted">Guardians told ({i.notifiedCount} notices).</p>}
      {canClose && (
        <div className="form form--inline">
          {i.status === 'OPEN' && (
            <>
              <Field label={`What was done about ${KINDS[i.kind].toLowerCase()} on ${i.route}`}>
                {(p) => (
                  <input {...p} value={note} maxLength={500} onChange={(e) => setNote(e.target.value)} />
                )}
              </Field>
              <Button
                disabled={note.trim().length < 5}
                onClick={() => void act('close', { resolution: note.trim() })}
              >
                {`Close ${KINDS[i.kind].toLowerCase()} on ${i.route}`}
              </Button>
            </>
          )}
          {!i.notifiedAt && i.kind !== 'BEHAVIOUR' && (
            <Button variant="quiet" onClick={() => void act('notify')}>
              {`Tell guardians about ${KINDS[i.kind].toLowerCase()} on ${i.route}`}
            </Button>
          )}
        </div>
      )}
      {error && <p role="alert">{error}</p>}
    </li>
  );
}

function Report({ routes, onSaved }: { routes: TransportRoute[]; onSaved: () => void }) {
  const session = useApiSession();
  const [routeId, setRouteId] = useState('');
  const [kind, setKind] = useState('DELAY');
  const [severity, setSeverity] = useState('MINOR');
  const [description, setDescription] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [saved, setSaved] = useState(false);
  const chosen = routeId || routes[0]?.id || '';
  const submit = async () => {
    setError(null);
    setSaved(false);
    try {
      await apiRequest(session, `/api/v1/routes/${chosen}/incidents`, {
        method: 'POST',
        body: { kind, severity, description: description.trim() },
      });
      setDescription('');
      setSaved(true);
      onSaved();
    } catch (e) {
      setError(message(e));
    }
  };
  if (routes.length === 0) return null;
  return (
    <form
      aria-label="Report an incident"
      className="form"
      onSubmit={(e) => {
        e.preventDefault();
        void submit();
      }}
    >
      <h3>Report an incident</h3>
      <Field label="Route">
        {(p) => (
          <select {...p} value={chosen} onChange={(e) => setRouteId(e.target.value)}>
            {routes.map((r) => (
              <option key={r.id} value={r.id}>
                {r.name}
              </option>
            ))}
          </select>
        )}
      </Field>
      <Field label="What kind">
        {(p) => (
          <select {...p} value={kind} onChange={(e) => setKind(e.target.value)}>
            {Object.entries(KINDS).map(([k, v]) => (
              <option key={k} value={k}>
                {v}
              </option>
            ))}
          </select>
        )}
      </Field>
      <Field label="How serious">
        {(p) => (
          <select {...p} value={severity} onChange={(e) => setSeverity(e.target.value)}>
            <option value="MINOR">Minor</option>
            <option value="MAJOR">Major</option>
          </select>
        )}
      </Field>
      <Field label="What happened">
        {(p) => (
          <textarea
            {...p}
            value={description}
            maxLength={500}
            onChange={(e) => setDescription(e.target.value)}
          />
        )}
      </Field>
      <Button type="submit" disabled={description.trim().length < 5}>
        Record incident
      </Button>
      {error && <p role="alert">{error}</p>}
      {saved && <p role="status">Incident recorded.</p>}
    </form>
  );
}
