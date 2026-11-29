import { useState, type FormEvent } from 'react';
import { ApiError, apiRequest } from '../api/client';
import type { Me } from '../api/types';
import { useApiSession } from '../app/session';
import { useApiResource } from '../app/useApiResource';
import { Button } from '../components/Button';
import { Field } from '../components/Field';
import { ErrorState, LoadingState } from '../components/States';

interface ClassTeacher {
  id: string;
  teacherPersonId: string;
  teacherName: string;
}
interface StaffMember {
  personId: string;
  displayName: string;
  roles: { roleKey: string }[];
}
interface ReportRow {
  studentId: string;
  schoolRef: string;
  name: string;
  present: number;
  late: number;
  absent: number;
  leave: number;
  percent: number | null;
}
interface Report {
  sectionLabel: string;
  daysTaken: number;
  students: ReportRow[];
}

const message = (e: unknown) => (e instanceof ApiError ? e.detail : 'Something went wrong. Try again.');
const isoDay = (d: Date) => d.toLocaleDateString('en-CA', { timeZone: 'Asia/Kolkata' });
const mayAssign = (me: Me) => me.roles.some((r) => r.roleKey === 'group_admin');
const mayManage = (me: Me) => me.roles.some((r) => ['group_admin', 'campus_admin'].includes(r.roleKey));

/** Class teachers and the attendance report for the class chosen on the attendance page. */
export function SectionPanels({ me, sectionId }: { me: Me; sectionId: string }) {
  return (
    <>
      <ClassTeachers me={me} sectionId={sectionId} />
      <AttendanceReport sectionId={sectionId} />
    </>
  );
}

function ClassTeachers({ me, sectionId }: { me: Me; sectionId: string }) {
  const session = useApiSession();
  const [list, reload] = useApiResource<ClassTeacher[]>(`/api/v1/sections/${sectionId}/class-teachers`);
  const [ending, setEnding] = useState<string | null>(null);
  const [reason, setReason] = useState('');
  const [problem, setProblem] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  async function run(work: () => Promise<unknown>) {
    setBusy(true);
    setProblem(null);
    try {
      await work();
      reload();
      return true;
    } catch (x) {
      setProblem(message(x));
      return false;
    } finally {
      setBusy(false);
    }
  }

  const end = async (e: FormEvent) => {
    e.preventDefault();
    if (reason.trim().length < 10) return setProblem('Give a reason of at least 10 characters.');
    const ok = await run(() =>
      apiRequest(session, `/api/v1/sections/${sectionId}/class-teachers/${ending}/end`, {
        method: 'POST',
        body: { reason: reason.trim() },
      }),
    );
    if (ok) {
      setEnding(null);
      setReason('');
    }
  };

  return (
    <section className="section" aria-labelledby="ct-h">
      <h2 id="ct-h" className="section__title">
        Class teachers
      </h2>
      {list.status === 'loading' && <LoadingState label="Loading class teachers" />}
      {list.status === 'error' && <ErrorState error={list.error} onRetry={reload} />}
      {list.status === 'ready' && list.data.length === 0 && (
        <p className="muted">No class teacher yet, so any teacher of the campus can mark this class.</p>
      )}
      {list.status === 'ready' && list.data.length > 0 && (
        <>
          <p className="muted">Only these teachers can mark this class.</p>
          <ul className="plain-list">
            {list.data.map((t) => (
              <li key={t.id}>
                {t.teacherName}{' '}
                {mayManage(me) && (
                  <Button
                    variant="quiet"
                    aria-label={`End ${t.teacherName} as class teacher`}
                    onClick={() => {
                      setEnding(t.id);
                      setReason('');
                    }}
                  >
                    End
                  </Button>
                )}
              </li>
            ))}
          </ul>
        </>
      )}
      {problem && <p role="alert">{problem}</p>}
      {ending && (
        <form className="form" onSubmit={end} noValidate>
          <Field label="Why does this end?" hint="Kept in the audit trail." required>
            {(p) => (
              <input {...p} value={reason} maxLength={300} onChange={(e) => setReason(e.target.value)} />
            )}
          </Field>
          <div className="form__actions">
            <Button type="submit" variant="primary" busy={busy}>
              End as class teacher
            </Button>
            <Button variant="secondary" onClick={() => setEnding(null)}>
              Cancel
            </Button>
          </div>
        </form>
      )}
      {mayAssign(me) && list.status === 'ready' && (
        <AssignClassTeacher
          sectionId={sectionId}
          taken={list.data.map((t) => t.teacherPersonId)}
          onDone={reload}
        />
      )}
    </section>
  );
}

function AssignClassTeacher({
  sectionId,
  taken,
  onDone,
}: {
  sectionId: string;
  taken: string[];
  onDone: () => void;
}) {
  const session = useApiSession();
  const [staff] = useApiResource<StaffMember[]>('/api/v1/staff');
  const [teacher, setTeacher] = useState('');
  const [problem, setProblem] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const teachers =
    staff.status === 'ready'
      ? staff.data.filter((m) => m.roles.some((r) => r.roleKey === 'teacher') && !taken.includes(m.personId))
      : [];

  const assign = async (e: FormEvent) => {
    e.preventDefault();
    if (!teacher) return setProblem('Choose a teacher.');
    setBusy(true);
    setProblem(null);
    try {
      await apiRequest(session, `/api/v1/sections/${sectionId}/class-teachers`, {
        method: 'POST',
        body: { teacherPersonId: teacher },
      });
      setTeacher('');
      onDone();
    } catch (x) {
      setProblem(message(x));
    } finally {
      setBusy(false);
    }
  };

  return (
    <form className="form form--inline" onSubmit={assign} noValidate>
      <Field label="Add a class teacher">
        {(p) => (
          <select {...p} value={teacher} onChange={(e) => setTeacher(e.target.value)}>
            <option value="">Choose a teacher</option>
            {teachers.map((t) => (
              <option key={t.personId} value={t.personId}>
                {t.displayName}
              </option>
            ))}
          </select>
        )}
      </Field>
      <Button type="submit" variant="primary" busy={busy}>
        Add
      </Button>
      {problem && <p role="alert">{problem}</p>}
    </form>
  );
}

function AttendanceReport({ sectionId }: { sectionId: string }) {
  const [from, setFrom] = useState(() => isoDay(new Date(Date.now() - 29 * 86400000)));
  const [to, setTo] = useState(() => isoDay(new Date()));
  const valid = from <= to && (Date.parse(to) - Date.parse(from)) / 86400000 < 92;
  const [report, reload] = useApiResource<Report>(
    valid ? `/api/v1/sections/${sectionId}/attendance/report?from=${from}&to=${to}` : null,
  );

  return (
    <section className="section" aria-labelledby="rep-h">
      <h2 id="rep-h" className="section__title">
        Attendance report
      </h2>
      <div className="form form--inline">
        <Field label="Report from">
          {(p) => (
            <input {...p} type="date" value={from} max={to} onChange={(e) => setFrom(e.target.value)} />
          )}
        </Field>
        <Field label="Report to">
          {(p) => <input {...p} type="date" value={to} min={from} onChange={(e) => setTo(e.target.value)} />}
        </Field>
      </div>
      {!valid && <p role="alert">Choose a range of at most 92 days, with the start before the end.</p>}
      {valid && report.status === 'loading' && <LoadingState label="Loading report" />}
      {valid && report.status === 'error' && <ErrorState error={report.error} onRetry={reload} />}
      {valid && report.status === 'ready' && (
        <>
          <p className="muted">
            Attendance was taken on {report.data.daysTaken} {report.data.daysTaken === 1 ? 'day' : 'days'}.
            Late counts as attended; leave is not counted.
          </p>
          <table className="table">
            <caption className="sr-only">Attendance for {report.data.sectionLabel}</caption>
            <thead>
              <tr>
                <th scope="col">Student</th>
                <th scope="col">Present</th>
                <th scope="col">Late</th>
                <th scope="col">Absent</th>
                <th scope="col">Leave</th>
                <th scope="col">Attendance</th>
              </tr>
            </thead>
            <tbody>
              {report.data.students.map((s) => (
                <tr key={s.studentId}>
                  <th scope="row">{s.name}</th>
                  <td>{s.present}</td>
                  <td>{s.late}</td>
                  <td>{s.absent}</td>
                  <td>{s.leave}</td>
                  <td>{s.percent === null ? '—' : `${s.percent}%`}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </>
      )}
    </section>
  );
}
