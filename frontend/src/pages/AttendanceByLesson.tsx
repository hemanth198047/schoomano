import { useState } from 'react';
import { ApiError, apiRequest } from '../api/client';
import type { Me } from '../api/types';
import { useApiSession } from '../app/session';
import { useApiResource } from '../app/useApiResource';
import { Button } from '../components/Button';
import { Field } from '../components/Field';
import { EmptyState, ErrorState, LoadingState } from '../components/States';
import { StatusBadge } from '../components/StatusBadge';

type LessonStatus = 'PRESENT' | 'ABSENT' | 'LATE';
const LABEL: Record<LessonStatus, string> = { PRESENT: 'Present', ABSENT: 'Absent', LATE: 'Late' };
const message = (e: unknown) => (e instanceof ApiError ? e.detail : 'Something went wrong. Try again.');

interface Lesson {
  periodId: string;
  ordinal: number;
  label: string;
  startsAt: string;
  endsAt: string;
  subject: string;
  teacher: string;
  substituted: boolean;
  taken: boolean;
  mayMark: boolean;
}
interface LessonDay {
  sectionLabel: string;
  lessons: Lesson[];
  students: { id: string; name: string }[];
  marks: { periodId: string; studentId: string; status: LessonStatus }[];
}

/** M06: who was in each lesson. Only the teacher taking the lesson (or the office) can mark it; others can see it. */
export function LessonRegister({ sectionId, date }: { sectionId: string; date: string }) {
  const session = useApiSession();
  const [day, reload] = useApiResource<LessonDay>(
    `/api/v1/sections/${sectionId}/period-attendance?date=${date}`,
  );
  const [open, setOpen] = useState<string | null>(null);
  const [edits, setEdits] = useState<Record<string, LessonStatus>>({});
  const [problem, setProblem] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  if (day.status === 'loading') return <LoadingState label="Loading lessons" />;
  if (day.status === 'error') return <p className="muted">Lessons for this day are not available.</p>;
  const { lessons, students, marks } = day.data;
  const current = lessons.find((l) => l.periodId === open) ?? null;
  const valueFor = (studentId: string): LessonStatus | undefined =>
    edits[studentId] ?? marks.find((m) => m.periodId === open && m.studentId === studentId)?.status;

  function choose(l: Lesson) {
    setOpen(l.periodId);
    setEdits({});
    setProblem(null);
  }

  async function save() {
    if (!current) return;
    const body = students
      .filter((s) => valueFor(s.id) !== undefined)
      .map((s) => ({ studentId: s.id, status: valueFor(s.id) }));
    if (body.length === 0) return setProblem('Mark at least one child first.');
    setBusy(true);
    setProblem(null);
    try {
      await apiRequest(session, `/api/v1/sections/${sectionId}/period-attendance`, {
        method: 'POST',
        body: { date, periodId: current.periodId, marks: body },
      });
      setEdits({});
      setOpen(null);
      reload();
    } catch (e) {
      setProblem(message(e));
    } finally {
      setBusy(false);
    }
  }

  return (
    <section className="section" aria-labelledby="by-lesson-h">
      <h2 id="by-lesson-h" className="section__title">
        By lesson
      </h2>
      {lessons.length === 0 ? (
        <p className="muted">This class has no lessons on this day.</p>
      ) : (
        <ul className="list">
          {lessons.map((l) => (
            <li key={l.periodId} className="list__item">
              <strong>{`${l.label} · ${l.subject}`}</strong> {`${l.startsAt}–${l.endsAt}`} — {l.teacher}
              {l.substituted ? ' (cover)' : ''}{' '}
              {l.taken ? (
                <StatusBadge tone="success">Taken</StatusBadge>
              ) : (
                <StatusBadge tone="neutral">Not taken</StatusBadge>
              )}{' '}
              <Button variant="secondary" onClick={() => choose(l)}>
                {l.mayMark ? `Mark ${l.subject}, ${l.label}` : `View ${l.subject}, ${l.label}`}
              </Button>
            </li>
          ))}
        </ul>
      )}
      {current && (
        <div className="form">
          <h3>{`${current.subject}, ${current.label}`}</h3>
          {problem && <p role="alert">{problem}</p>}
          <ul className="list">
            {students.map((s) => (
              <li key={s.id} className="list__item">
                {s.name}{' '}
                {current.mayMark ? (
                  (Object.keys(LABEL) as LessonStatus[]).map((v) => (
                    <Button
                      key={v}
                      variant={valueFor(s.id) === v ? 'primary' : 'secondary'}
                      aria-pressed={valueFor(s.id) === v}
                      onClick={() => setEdits({ ...edits, [s.id]: v })}
                    >
                      {`${LABEL[v]}, ${s.name}`}
                    </Button>
                  ))
                ) : (
                  <span>{valueFor(s.id) ? LABEL[valueFor(s.id) as LessonStatus] : 'Not marked'}</span>
                )}
              </li>
            ))}
          </ul>
          {current.mayMark && (
            <Button onClick={() => void save()} disabled={busy}>
              Save lesson attendance
            </Button>
          )}
        </div>
      )}
    </section>
  );
}

interface ChildDay {
  date: string;
  status: string;
  classLabel: string;
}
interface ChildAttendance {
  days: ChildDay[];
  present: number;
  absent: number;
  late: number;
  leave: number;
}
interface ChildLessons {
  lessons: {
    date: string;
    ordinal: number;
    label: string;
    subject: string;
    status: LessonStatus;
    dayStatus: string | null;
  }[];
  missed: number;
  late: number;
  missedWhilePresentForTheDay: number;
}

const iso = (d: Date) => d.toLocaleDateString('en-CA', { timeZone: 'Asia/Kolkata' });
const DAY = { PRESENT: 'Present', ABSENT: 'Absent', LATE: 'Late', LEAVE: 'On leave' } as Record<
  string,
  string
>;

/** The guardian's own view: each child's daily attendance for the last 30 days and the lessons they missed. */
export function GuardianAttendance({ me }: { me: Me }) {
  const kids = me.children.filter((c) => c.capabilities.includes('VIEW_ATTENDANCE'));
  const [chosen, setChosen] = useState(kids[0]?.studentId ?? '');
  const [{ from, to }] = useState(() => ({
    from: iso(new Date(Date.now() - 29 * 86400000)),
    to: iso(new Date()),
  }));
  const [days] = useApiResource<ChildAttendance>(
    chosen ? `/api/v1/students/${chosen}/attendance?from=${from}&to=${to}` : null,
  );
  const [lessons] = useApiResource<ChildLessons>(
    chosen ? `/api/v1/students/${chosen}/period-attendance?from=${from}&to=${to}` : null,
  );

  if (kids.length === 0) {
    return (
      <EmptyState title="Nothing to show">
        <p>You do not have attendance access for any child. Ask the school office.</p>
      </EmptyState>
    );
  }
  return (
    <>
      {kids.length > 1 && (
        <Field label="Child">
          {(p) => (
            <select {...p} value={chosen} onChange={(e) => setChosen(e.target.value)}>
              {kids.map((k) => (
                <option key={k.studentId} value={k.studentId}>
                  {k.displayName}
                </option>
              ))}
            </select>
          )}
        </Field>
      )}
      <section className="section" aria-labelledby="child-days-h">
        <h2 id="child-days-h" className="section__title">
          Last 30 days
        </h2>
        {days.status === 'loading' && <LoadingState label="Loading attendance" />}
        {days.status === 'error' && <ErrorState error={days.error} />}
        {days.status === 'ready' && (
          <>
            <p>{`Present ${days.data.present} · Absent ${days.data.absent} · Late ${days.data.late} · On leave ${days.data.leave}`}</p>
            {days.data.days.length === 0 ? (
              <p className="muted">No attendance has been marked yet.</p>
            ) : (
              <ul className="list">
                {days.data.days
                  .filter((d) => d.status !== 'PRESENT')
                  .map((d) => (
                    <li key={d.date} className="list__item">{`${d.date} — ${DAY[d.status] ?? d.status}`}</li>
                  ))}
              </ul>
            )}
          </>
        )}
      </section>
      <section className="section" aria-labelledby="child-lessons-h">
        <h2 id="child-lessons-h" className="section__title">
          Lessons missed
        </h2>
        {lessons.status === 'ready' && (
          <>
            <p>{`Absent from ${lessons.data.missed} lesson${lessons.data.missed === 1 ? '' : 's'}; late to ${lessons.data.late}.`}</p>
            {lessons.data.missedWhilePresentForTheDay > 0 && (
              <p role="status">
                {`${lessons.data.missedWhilePresentForTheDay} of these were on days marked present in the morning register.`}
              </p>
            )}
            <ul className="list">
              {lessons.data.lessons
                .filter((l) => l.status !== 'PRESENT')
                .map((l) => (
                  <li key={`${l.date}-${l.ordinal}`} className="list__item">
                    {`${l.date} — ${l.subject || l.label} (${l.label}): ${l.status === 'ABSENT' ? 'absent' : 'late'}`}
                  </li>
                ))}
            </ul>
          </>
        )}
      </section>
    </>
  );
}
