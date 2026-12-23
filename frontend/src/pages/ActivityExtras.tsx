import { useState } from 'react';
import { ApiError, apiRequest } from '../api/client';
import type { Activity, ActivityAchievement, ActivityMember } from '../api/types';
import { useApiSession } from '../app/session';
import { useApiResource } from '../app/useApiResource';
import { Button } from '../components/Button';
import { Field } from '../components/Field';
import { formatDay } from '../lib/format';
import { CertificateButton } from './CertificateButton';

const LEVELS: Record<ActivityAchievement['level'], string> = {
  SCHOOL: 'School',
  DISTRICT: 'District',
  STATE: 'State',
  NATIONAL: 'National',
  INTERNATIONAL: 'International',
};

const message = (e: unknown) => (e instanceof ApiError ? e.detail : 'Something went wrong.');
const todayIst = () => new Date(Date.now() + 5.5 * 3600 * 1000).toISOString().slice(0, 10);

/** Change the seat limit and the lead of an open activity. */
export function EditActivity({ activity, onSaved }: { activity: Activity; onSaved: () => void }) {
  const session = useApiSession();
  const [capacity, setCapacity] = useState(activity.capacity === null ? '' : String(activity.capacity));
  const [lead, setLead] = useState(activity.leadName ?? '');
  const [error, setError] = useState<string | null>(null);
  const seats = Number(capacity);
  const validSeats = capacity === '' || (Number.isInteger(seats) && seats >= 1 && seats <= 500);
  async function save() {
    setError(null);
    try {
      await apiRequest(session, `/api/v1/activities/${activity.id}`, {
        method: 'PATCH',
        body: { capacity: capacity === '' ? undefined : seats, leadName: lead.trim() },
      });
      onSaved();
    } catch (e) {
      setError(message(e));
    }
  }
  return (
    <div>
      <div className="form form--inline">
        <Field label={`Seats in ${activity.name}`} hint={`${activity.members} taken`}>
          {(p) => (
            <input
              {...p}
              inputMode="numeric"
              value={capacity}
              onChange={(e) => setCapacity(e.target.value)}
            />
          )}
        </Field>
        <Field label={`Lead of ${activity.name}`}>
          {(p) => <input {...p} value={lead} onChange={(e) => setLead(e.target.value)} />}
        </Field>
        <Button variant="secondary" disabled={!validSeats} onClick={() => void save()}>
          {`Save ${activity.name}`}
        </Button>
      </div>
      {error && (
        <p className="notice" role="alert">
          {error}
        </p>
      )}
    </div>
  );
}

/** What the activity's members have achieved. Leaders and the office record; the office voids a wrong entry. */
export function Achievements({
  activity,
  members,
  canRecord,
  canVoid,
}: {
  activity: Activity;
  members: ActivityMember[];
  canRecord: boolean;
  canVoid: boolean;
}) {
  const session = useApiSession();
  const [list, reload] = useApiResource<ActivityAchievement[]>(
    `/api/v1/activities/${activity.id}/achievements`,
  );
  const [studentId, setStudentId] = useState('');
  const [title, setTitle] = useState('');
  const [level, setLevel] = useState<ActivityAchievement['level']>('SCHOOL');
  const [day, setDay] = useState(todayIst());
  const [voiding, setVoiding] = useState<string | null>(null);
  const [reason, setReason] = useState('');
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

  async function record() {
    if (
      await post(`/api/v1/activities/${activity.id}/achievements`, {
        studentId,
        title: title.trim(),
        level,
        achievedOn: day,
      })
    ) {
      setTitle('');
    }
  }

  if (list.status !== 'ready') return null;
  if (list.data.length === 0 && !canRecord) return null;
  return (
    <section aria-label={`Achievements in ${activity.name}`}>
      <h4>Achievements</h4>
      {list.data.length === 0 ? (
        <p className="muted">None recorded yet.</p>
      ) : (
        <ul className="plain-list">
          {list.data.map((a) => (
            <li key={a.id}>
              {a.voided ? (
                <span className="muted">
                  <s>
                    {a.studentName}: {a.title}
                  </s>{' '}
                  (voided: {a.voidReason})
                </span>
              ) : (
                <>
                  <strong>{a.studentName}</strong>: {a.title}{' '}
                  <span className="muted">
                    {LEVELS[a.level]} level, {formatDay(a.achievedOn)}
                  </span>
                </>
              )}{' '}
              {!a.voided && (
                <CertificateButton achievementId={a.id} label={`${a.title} for ${a.studentName}`} />
              )}{' '}
              {canVoid && !a.voided && (
                <Button
                  variant="quiet"
                  onClick={() => {
                    setVoiding(voiding === a.id ? null : a.id);
                    setReason('');
                  }}
                >
                  {`Void ${a.title} for ${a.studentName}`}
                </Button>
              )}
              {voiding === a.id && (
                <div className="form form--inline">
                  <Field label="Why is this being voided?" hint="At least 10 characters. It stays on record.">
                    {(p) => <input {...p} value={reason} onChange={(e) => setReason(e.target.value)} />}
                  </Field>
                  <Button
                    variant="secondary"
                    disabled={reason.trim().length < 10}
                    onClick={() =>
                      void post(`/api/v1/activity-achievements/${a.id}/void`, { reason: reason.trim() }).then(
                        (ok) => ok && setVoiding(null),
                      )
                    }
                  >
                    Confirm void
                  </Button>
                </div>
              )}
            </li>
          ))}
        </ul>
      )}
      {canRecord && members.length > 0 && (
        <div className="form form--inline">
          <Field label={`Student (${activity.name})`}>
            {(p) => (
              <select {...p} value={studentId} onChange={(e) => setStudentId(e.target.value)}>
                <option value="">Choose a member</option>
                {members.map((m) => (
                  <option key={m.id} value={m.studentId}>
                    {m.name}
                  </option>
                ))}
              </select>
            )}
          </Field>
          <Field label="What was achieved">
            {(p) => <input {...p} value={title} onChange={(e) => setTitle(e.target.value)} />}
          </Field>
          <Field label="Level">
            {(p) => (
              <select
                {...p}
                value={level}
                onChange={(e) => setLevel(e.target.value as ActivityAchievement['level'])}
              >
                {Object.entries(LEVELS).map(([k, v]) => (
                  <option key={k} value={k}>
                    {v}
                  </option>
                ))}
              </select>
            )}
          </Field>
          <Field label="Date">
            {(p) => (
              <input
                {...p}
                type="date"
                max={todayIst()}
                value={day}
                onChange={(e) => setDay(e.target.value)}
              />
            )}
          </Field>
          <Button
            variant="secondary"
            disabled={studentId === '' || title.trim().length < 3 || day === ''}
            onClick={() => void record()}
          >
            Record achievement
          </Button>
        </div>
      )}
      {error && (
        <p className="notice" role="alert">
          {error}
        </p>
      )}
    </section>
  );
}
