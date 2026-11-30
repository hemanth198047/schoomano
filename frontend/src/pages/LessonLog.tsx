import { useState } from 'react';
import { ApiError, apiRequest } from '../api/client';
import type { LessonLogEntry, LessonSlot, Me } from '../api/types';
import { useApiSession } from '../app/session';
import { useApiResource } from '../app/useApiResource';
import { Button } from '../components/Button';
import { Field } from '../components/Field';
import { EmptyState, ErrorState, LoadingState } from '../components/States';

const todayIst = () => new Date(Date.now() + 5.5 * 3600 * 1000).toISOString().slice(0, 10);
const message = (e: unknown) => (e instanceof ApiError ? e.detail : 'Something went wrong. Try again.');

/** What was taught, period by period, set against the class timetable. */
export function LessonLog({ sectionId, canWrite }: { me?: Me; sectionId: string; canWrite: boolean }) {
  const session = useApiSession();
  const [date, setDate] = useState(todayIst());
  const [slots, reloadSlots] = useApiResource<LessonSlot[]>(
    `/api/v1/sections/${sectionId}/lesson-log/slots?date=${date}`,
  );
  const [recent, reloadRecent] = useApiResource<LessonLogEntry[]>(`/api/v1/sections/${sectionId}/lesson-log`);
  const [open, setOpen] = useState<string | null>(null);
  const [summary, setSummary] = useState('');
  const [planId, setPlanId] = useState('');
  const [error, setError] = useState<string | null>(null);

  async function save(slot: LessonSlot) {
    setError(null);
    try {
      await apiRequest(session, `/api/v1/sections/${sectionId}/lesson-log`, {
        method: 'PUT',
        body: {
          subjectId: slot.subjectId,
          taughtOn: date,
          periodId: slot.periodId,
          lessonPlanId: planId || undefined,
          summary: summary.trim(),
        },
      });
      setOpen(null);
      setSummary('');
      setPlanId('');
      reloadSlots();
      reloadRecent();
    } catch (e) {
      setError(message(e));
    }
  }

  return (
    <section aria-labelledby="lesson-log-h">
      <h2 id="lesson-log-h">Lesson log</h2>
      <div className="form form--inline">
        <Field label="Date">
          {(p) => (
            <input
              {...p}
              type="date"
              max={todayIst()}
              value={date}
              onChange={(e) => setDate(e.target.value)}
            />
          )}
        </Field>
      </div>
      {slots.status === 'loading' && <LoadingState label="Loading timetable" />}
      {slots.status === 'error' && <ErrorState error={slots.error} onRetry={reloadSlots} />}
      {error && <p role="alert">{error}</p>}
      {slots.status === 'ready' &&
        (slots.data.length === 0 ? (
          <EmptyState title="No lessons on the timetable for this day" />
        ) : (
          <ul className="plain-list" aria-label="Timetable for the day">
            {slots.data.map((s) => {
              const key = `${s.periodId}:${s.subjectId}`;
              return (
                <li key={key}>
                  <p>
                    <strong>{s.periodLabel}</strong> {s.subjectName}{' '}
                    <span className="muted">{s.teacher}</span>
                  </p>
                  {s.logged && (
                    <p>
                      Taught: {s.logged.summary}
                      {s.logged.planTitle ? ` (plan: ${s.logged.planTitle})` : ''}
                    </p>
                  )}
                  {canWrite &&
                    (open === key ? (
                      <>
                        <Field label="What was taught?" hint="3 to 500 characters">
                          {(p) => (
                            <textarea
                              {...p}
                              rows={2}
                              value={summary}
                              maxLength={500}
                              onChange={(e) => setSummary(e.target.value)}
                            />
                          )}
                        </Field>
                        <PlanPicker
                          sectionId={sectionId}
                          subjectId={s.subjectId}
                          value={planId}
                          onChange={setPlanId}
                        />
                        <p className="form__actions">
                          <Button disabled={summary.trim().length < 3} onClick={() => void save(s)}>
                            Save lesson
                          </Button>{' '}
                          <Button variant="quiet" onClick={() => setOpen(null)}>
                            Cancel
                          </Button>
                        </p>
                      </>
                    ) : (
                      <Button
                        variant="quiet"
                        onClick={() => {
                          setOpen(key);
                          setSummary(s.logged?.summary ?? '');
                          setPlanId(s.logged?.lessonPlanId ?? '');
                        }}
                      >{`${s.logged ? 'Correct' : 'Log'} ${s.subjectName}, ${s.periodLabel}`}</Button>
                    ))}
                </li>
              );
            })}
          </ul>
        ))}
      <h3>Recent lessons</h3>
      {recent.status === 'ready' &&
        (recent.data.length === 0 ? (
          <p className="muted">Nothing logged in the last 14 days.</p>
        ) : (
          <ul className="plain-list" aria-label="Recent lessons">
            {recent.data.map((l) => (
              <li key={l.id}>
                {l.taughtOn} {l.periodLabel ?? ''} {l.subjectName}: {l.summary}{' '}
                <span className="muted">{l.recordedBy}</span>
              </li>
            ))}
          </ul>
        ))}
    </section>
  );
}

/** Offers the lesson plans written for this class's grade and subject. Shown only when there are some. */
function PlanPicker({
  sectionId,
  subjectId,
  value,
  onChange,
}: {
  sectionId: string;
  subjectId: string;
  value: string;
  onChange: (id: string) => void;
}) {
  const [plans] = useApiResource<{ id: string; title: string; unitTitle: string }[]>(
    `/api/v1/sections/${sectionId}/lesson-log/plans?subjectId=${subjectId}`,
  );
  if (plans.status !== 'ready' || !Array.isArray(plans.data) || plans.data.length === 0) return null;
  return (
    <Field label="Lesson plan used" hint="Optional">
      {(p) => (
        <select {...p} value={value} onChange={(e) => onChange(e.target.value)}>
          <option value="">No plan</option>
          {plans.data.map((x) => (
            <option key={x.id} value={x.id}>
              {x.unitTitle}: {x.title}
            </option>
          ))}
        </select>
      )}
    </Field>
  );
}
