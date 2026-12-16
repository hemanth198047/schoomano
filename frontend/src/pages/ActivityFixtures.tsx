import { useState, type FormEvent } from 'react';
import { ApiError, apiRequest } from '../api/client';
import { useApiSession } from '../app/session';
import { useApiResource } from '../app/useApiResource';
import { Button } from '../components/Button';
import { Field } from '../components/Field';
import { StatusBadge } from '../components/StatusBadge';
import { formatDay } from '../lib/format';

const message = (e: unknown) => (e instanceof ApiError ? e.detail : 'Something went wrong. Try again.');

interface Fixture {
  id: string;
  fixtureOn: string;
  opponent: string;
  venue: string | null;
  homeAway: 'HOME' | 'AWAY' | 'NEUTRAL';
  status: 'SCHEDULED' | 'PLAYED' | 'CANCELLED';
  ourScore: number | null;
  theirScore: number | null;
  outcome: 'WON' | 'LOST' | 'DRAWN' | null;
  cancelReason: string | null;
}

/** M18 fixtures: matches against other schools, played with a score or cancelled with a reason. */
export function ActivityFixtures({ activityId, manage }: { activityId: string; manage: boolean }) {
  const session = useApiSession();
  const [list, reload] = useApiResource<Fixture[]>(`/api/v1/activities/${activityId}/fixtures`);
  const [form, setForm] = useState({ fixtureOn: '', opponent: '', venue: '', homeAway: 'HOME' });
  const [open, setOpen] = useState<{ id: string; kind: 'result' | 'cancel' } | null>(null);
  const [scores, setScores] = useState({ ours: '', theirs: '', reason: '' });
  const [error, setError] = useState<string | null>(null);

  async function post(path: string, body: unknown) {
    setError(null);
    try {
      await apiRequest(session, path, { method: 'POST', body });
      reload();
      return true;
    } catch (e) {
      setError(message(e));
      return false;
    }
  }

  async function add(e: FormEvent) {
    e.preventDefault();
    if (!form.fixtureOn || form.opponent.trim().length < 2)
      return setError('Give the date and the other side.');
    if (await post(`/api/v1/activities/${activityId}/fixtures`, form))
      setForm({ fixtureOn: '', opponent: '', venue: '', homeAway: 'HOME' });
  }

  if (list.status !== 'ready') return null;
  return (
    <section aria-label="Fixtures">
      <h3>Fixtures</h3>
      {error && <p role="alert">{error}</p>}
      {list.data.length === 0 && <p className="muted">No fixtures yet.</p>}
      <ul className="plain-list">
        {list.data.map((f) => (
          <li key={f.id}>
            <strong>{`${formatDay(f.fixtureOn)} · ${f.homeAway === 'HOME' ? 'v' : f.homeAway === 'AWAY' ? 'at' : 'v'} ${f.opponent}`}</strong>
            {f.venue ? ` (${f.venue})` : ''}{' '}
            {f.status === 'SCHEDULED' && <StatusBadge tone="info">Scheduled</StatusBadge>}
            {f.status === 'PLAYED' && (
              <StatusBadge
                tone={f.outcome === 'WON' ? 'success' : f.outcome === 'LOST' ? 'danger' : 'neutral'}
              >
                {`${f.outcome === 'WON' ? 'Won' : f.outcome === 'LOST' ? 'Lost' : 'Drawn'} ${f.ourScore}–${f.theirScore}`}
              </StatusBadge>
            )}
            {f.status === 'CANCELLED' && (
              <StatusBadge tone="warning">{`Cancelled: ${f.cancelReason}`}</StatusBadge>
            )}{' '}
            {manage && f.status === 'SCHEDULED' && (
              <>
                <Button
                  variant="secondary"
                  onClick={() => setOpen({ id: f.id, kind: 'result' })}
                >{`Record result v ${f.opponent}`}</Button>{' '}
                <Button
                  variant="secondary"
                  onClick={() => setOpen({ id: f.id, kind: 'cancel' })}
                >{`Cancel fixture v ${f.opponent}`}</Button>
              </>
            )}
            {open?.id === f.id && open.kind === 'result' && (
              <div className="form form--inline">
                <Field label="Our score">
                  {(p) => (
                    <input
                      {...p}
                      inputMode="numeric"
                      value={scores.ours}
                      onChange={(e) => setScores({ ...scores, ours: e.target.value })}
                    />
                  )}
                </Field>
                <Field label="Their score">
                  {(p) => (
                    <input
                      {...p}
                      inputMode="numeric"
                      value={scores.theirs}
                      onChange={(e) => setScores({ ...scores, theirs: e.target.value })}
                    />
                  )}
                </Field>
                <Button
                  disabled={scores.ours === '' || scores.theirs === ''}
                  onClick={async () => {
                    if (
                      await post(`/api/v1/activity-fixtures/${f.id}/result`, {
                        ourScore: Number(scores.ours),
                        theirScore: Number(scores.theirs),
                      })
                    ) {
                      setOpen(null);
                      setScores({ ours: '', theirs: '', reason: '' });
                    }
                  }}
                >
                  Save result
                </Button>
              </div>
            )}
            {open?.id === f.id && open.kind === 'cancel' && (
              <div className="form form--inline">
                <Field label="Why it is cancelled">
                  {(p) => (
                    <input
                      {...p}
                      value={scores.reason}
                      maxLength={200}
                      onChange={(e) => setScores({ ...scores, reason: e.target.value })}
                    />
                  )}
                </Field>
                <Button
                  disabled={scores.reason.trim().length < 5}
                  onClick={async () => {
                    if (
                      await post(`/api/v1/activity-fixtures/${f.id}/cancel`, { reason: scores.reason.trim() })
                    ) {
                      setOpen(null);
                      setScores({ ours: '', theirs: '', reason: '' });
                    }
                  }}
                >
                  Cancel the fixture
                </Button>
              </div>
            )}
          </li>
        ))}
      </ul>
      {manage && (
        <form className="form" onSubmit={add} noValidate>
          <Field label="Fixture date">
            {(p) => (
              <input
                {...p}
                type="date"
                value={form.fixtureOn}
                onChange={(e) => setForm({ ...form, fixtureOn: e.target.value })}
              />
            )}
          </Field>
          <Field label="Opponent">
            {(p) => (
              <input
                {...p}
                value={form.opponent}
                maxLength={80}
                onChange={(e) => setForm({ ...form, opponent: e.target.value })}
              />
            )}
          </Field>
          <Field label="Venue (optional)">
            {(p) => (
              <input
                {...p}
                value={form.venue}
                maxLength={80}
                onChange={(e) => setForm({ ...form, venue: e.target.value })}
              />
            )}
          </Field>
          <Field label="Home or away">
            {(p) => (
              <select
                {...p}
                value={form.homeAway}
                onChange={(e) => setForm({ ...form, homeAway: e.target.value })}
              >
                <option value="HOME">Home</option>
                <option value="AWAY">Away</option>
                <option value="NEUTRAL">Neutral ground</option>
              </select>
            )}
          </Field>
          <Button type="submit">Add fixture</Button>
        </form>
      )}
    </section>
  );
}
