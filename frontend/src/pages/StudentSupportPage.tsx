import { useState } from 'react';
import { CaseShares } from './SupportMessages';
import { ApiError, apiRequest } from '../api/client';
import type {
  AcademicStructure,
  Campus,
  Me,
  StudentListItem,
  SupportCaseDetail,
  SupportCaseSummary,
  SupportGoal,
  SupportStatus,
} from '../api/types';
import { useApiSession } from '../app/session';
import { useApiResource } from '../app/useApiResource';
import { Button } from '../components/Button';
import { Field } from '../components/Field';
import { PageHeader } from '../components/PageHeader';
import { EmptyState, ErrorState, LoadingState } from '../components/States';
import { StatusBadge } from '../components/StatusBadge';
import { ConcernInbox, RaiseConcern } from './StudentConcerns';
import { CaseFiles } from './StudentCaseFiles';
import { MyReferrals, Referrals } from './StudentReferrals';

/** Only the principal, administrators and counsellors hold student-support access; the server decides, this just hides the screen. */
export const canSeeStudentSupport = (me: Me) =>
  me.roles.some((r) => ['principal', 'campus_admin', 'group_admin', 'counsellor'].includes(r.roleKey));

const isCounsellor = (me: Me) => me.roles.some((r) => r.roleKey === 'counsellor');

/** Teachers may tell the school about a worry, but cannot read any case. */
const canRaiseConcern = (me: Me) => me.roles.some((r) => r.roleKey === 'teacher');

const CATEGORIES: Record<string, string> = {
  LEARNING: 'Learning',
  BEHAVIOUR: 'Behaviour',
  WELLBEING: 'Wellbeing',
  ATTENDANCE: 'Attendance',
  FAMILY: 'Family',
  OTHER: 'Other',
};
const STATUS_LABEL: Record<SupportStatus, string> = {
  OPEN: 'Open',
  MONITORING: 'Monitoring',
  CLOSED: 'Closed',
};
const message = (e: unknown) => (e instanceof ApiError ? e.detail : 'Something went wrong. Try again.');

export function StudentSupportPage({
  me,
  campuses,
  selectedCampusId,
}: {
  me: Me;
  campuses: Campus[];
  selectedCampusId: string | null;
}) {
  const [chosenCampus, setChosenCampus] = useState<string | null>(null);
  const campusId = selectedCampusId ?? chosenCampus ?? campuses[0]?.id ?? null;
  const [structure] = useApiResource<AcademicStructure>(
    campusId === null ? null : `/api/v1/campuses/${campusId}/academic-structure`,
  );
  return (
    <>
      <PageHeader
        title="Student support"
        lead="Confidential cases about children who need extra help. Every time a case is opened it is recorded."
      />
      {!canSeeStudentSupport(me) && !canRaiseConcern(me) ? (
        <EmptyState title="Not available">
          <p>
            Student support cases are limited to the principal and administrators. Teachers can raise a
            concern.
          </p>
        </EmptyState>
      ) : (
        <>
          {selectedCampusId === null && campuses.length > 1 && (
            <div className="form form--inline">
              <Field label="Campus">
                {(p) => (
                  <select {...p} value={campusId ?? ''} onChange={(e) => setChosenCampus(e.target.value)}>
                    {campuses.map((c) => (
                      <option key={c.id} value={c.id}>
                        {c.name}
                      </option>
                    ))}
                  </select>
                )}
              </Field>
            </div>
          )}
          {structure.status === 'loading' && <LoadingState label="Loading" />}
          {structure.status === 'error' && <ErrorState error={structure.error} />}
          {structure.status === 'ready' && !structure.data.year && (
            <EmptyState title="No academic year yet" />
          )}
          {structure.status === 'ready' && structure.data.year && (
            <>
              {canRaiseConcern(me) && <RaiseConcern yearId={structure.data.year.id} />}
              {canSeeStudentSupport(me) && (
                <Cases
                  key={structure.data.year.id}
                  yearId={structure.data.year.id}
                  personId={me.personId}
                  counsellor={isCounsellor(me)}
                />
              )}
            </>
          )}
        </>
      )}
    </>
  );
}

function Cases({ yearId, personId, counsellor }: { yearId: string; personId: string; counsellor: boolean }) {
  const [status, setStatus] = useState('');
  const [list, reload] = useApiResource<SupportCaseSummary[]>(
    `/api/v1/academic-years/${yearId}/support-cases${status ? `?status=${status}` : ''}`,
  );
  const [openId, setOpenId] = useState<string | null>(null);
  return (
    <>
      {counsellor && <MyReferrals yearId={yearId} onOpenCase={setOpenId} />}
      <ConcernInbox
        yearId={yearId}
        onTaken={(id) => {
          reload();
          setOpenId(id);
        }}
      />
      <NewCase
        yearId={yearId}
        onCreated={(id) => {
          reload();
          setOpenId(id);
        }}
      />
      <section aria-labelledby="cases-h">
        <h2 id="cases-h">Cases</h2>
        <div className="form form--inline">
          <Field label="Show">
            {(p) => (
              <select {...p} value={status} onChange={(e) => setStatus(e.target.value)}>
                <option value="">Everything</option>
                {(Object.keys(STATUS_LABEL) as SupportStatus[]).map((k) => (
                  <option key={k} value={k}>
                    {STATUS_LABEL[k]}
                  </option>
                ))}
              </select>
            )}
          </Field>
        </div>
        {list.status === 'loading' && <LoadingState label="Loading cases" />}
        {list.status === 'error' && <ErrorState error={list.error} onRetry={reload} />}
        {list.status === 'ready' &&
          (list.data.length === 0 ? (
            <EmptyState title="No cases here" />
          ) : (
            <ul className="plain-list">
              {list.data.map((c) => (
                <li key={c.id}>
                  <p>
                    <strong>{c.studentName}</strong>: {c.title}{' '}
                    <span className="muted">{CATEGORIES[c.category] ?? c.category}</span>{' '}
                    <StatusBadge
                      tone={c.status === 'CLOSED' ? 'neutral' : c.status === 'OPEN' ? 'warning' : 'info'}
                    >
                      {STATUS_LABEL[c.status]}
                    </StatusBadge>{' '}
                    {c.reviewDue && <StatusBadge tone="warning">Review due</StatusBadge>}{' '}
                    <Button variant="quiet" onClick={() => setOpenId(openId === c.id ? null : c.id)}>
                      {openId === c.id
                        ? `Close ${c.studentName}'s case view`
                        : `Open ${c.studentName}'s case`}
                    </Button>
                  </p>
                  {openId === c.id && (
                    <CaseView key={c.id} id={c.id} yearId={yearId} personId={personId} onChanged={reload} />
                  )}
                </li>
              ))}
            </ul>
          ))}
      </section>
    </>
  );
}

function NewCase({ yearId, onCreated }: { yearId: string; onCreated: (id: string) => void }) {
  const session = useApiSession();
  const [query, setQuery] = useState('');
  const [submitted, setSubmitted] = useState('');
  const [student, setStudent] = useState<StudentListItem | null>(null);
  const [category, setCategory] = useState('WELLBEING');
  const [title, setTitle] = useState('');
  const [note, setNote] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [found] = useApiResource<{ students: StudentListItem[] }>(
    submitted ? `/api/v1/academic-years/${yearId}/students?limit=8&q=${encodeURIComponent(submitted)}` : null,
  );

  async function create() {
    if (!student) return;
    setBusy(true);
    setError(null);
    try {
      const c = await apiRequest<SupportCaseSummary>(
        session,
        `/api/v1/students/${student.id}/support-cases`,
        {
          method: 'POST',
          body: { category, title: title.trim(), firstNote: note.trim() || undefined },
        },
      );
      setStudent(null);
      setTitle('');
      setNote('');
      onCreated(c.id);
    } catch (e) {
      setError(message(e));
    } finally {
      setBusy(false);
    }
  }

  return (
    <section aria-labelledby="new-case-h">
      <h2 id="new-case-h">Open a case</h2>
      {!student ? (
        <>
          <div className="form form--inline">
            <Field label="Find the child" hint="Name or school reference">
              {(p) => <input {...p} value={query} onChange={(e) => setQuery(e.target.value)} />}
            </Field>
          </div>
          <p className="form__actions">
            <Button disabled={query.trim().length < 2} onClick={() => setSubmitted(query.trim())}>
              Search
            </Button>
          </p>
          {found.status === 'ready' && (
            <ul className="plain-list">
              {found.data.students.map((s) => (
                <li key={s.id}>
                  {s.displayName} <span className="muted">{s.schoolRef}</span>{' '}
                  <Button variant="quiet" onClick={() => setStudent(s)}>{`Choose ${s.displayName}`}</Button>
                </li>
              ))}
            </ul>
          )}
        </>
      ) : (
        <>
          <p>
            Case for <strong>{student.displayName}</strong>{' '}
            <Button variant="quiet" onClick={() => setStudent(null)}>
              Choose someone else
            </Button>
          </p>
          <div className="form form--inline">
            <Field label="Category">
              {(p) => (
                <select {...p} value={category} onChange={(e) => setCategory(e.target.value)}>
                  {Object.entries(CATEGORIES).map(([k, v]) => (
                    <option key={k} value={k}>
                      {v}
                    </option>
                  ))}
                </select>
              )}
            </Field>
            <Field label="Title">
              {(p) => (
                <input {...p} value={title} maxLength={120} onChange={(e) => setTitle(e.target.value)} />
              )}
            </Field>
            <Field label="First note" hint="Optional">
              {(p) => (
                <input {...p} value={note} maxLength={4000} onChange={(e) => setNote(e.target.value)} />
              )}
            </Field>
          </div>
          {error && (
            <p className="notice" role="alert">
              {error}
            </p>
          )}
          <p className="form__actions">
            <Button
              variant="primary"
              busy={busy}
              disabled={title.trim().length < 2}
              onClick={() => void create()}
            >
              Open case
            </Button>
          </p>
        </>
      )}
    </section>
  );
}

function CaseView({
  id,
  yearId,
  personId,
  onChanged,
}: {
  id: string;
  yearId: string;
  personId: string;
  onChanged: () => void;
}) {
  const session = useApiSession();
  const [detail, reload] = useApiResource<SupportCaseDetail>(`/api/v1/support-cases/${id}`);
  const [note, setNote] = useState('');
  const [reason, setReason] = useState('');
  const [closing, setClosing] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  if (detail.status === 'loading') return <LoadingState label="Opening case" />;
  if (detail.status === 'error') return <ErrorState error={detail.error} onRetry={reload} />;
  const { summary, notes, closedReason, goals, referrals, files } = detail.data;
  const closed = summary.status === 'CLOSED';

  async function run(fn: () => Promise<unknown>) {
    setBusy(true);
    setError(null);
    try {
      await fn();
      setNote('');
      setReason('');
      setClosing(false);
      reload();
      onChanged();
    } catch (e) {
      setError(message(e));
    } finally {
      setBusy(false);
    }
  }
  const change = (to: SupportStatus) =>
    run(() =>
      apiRequest(session, `/api/v1/support-cases/${id}/status`, {
        method: 'POST',
        body: { status: to, reason: to === 'CLOSED' ? reason.trim() : undefined },
      }),
    );

  return (
    <div>
      <ol className="plain-list" aria-label="Notes">
        {notes.map((n) => (
          <li key={n.id}>
            <p>{n.body}</p>
            <p className="muted">
              {n.author}, {n.at.slice(0, 10)}
            </p>
          </li>
        ))}
      </ol>
      <Goals caseId={id} goals={goals} closed={closed} onChanged={reload} />
      <Referrals
        caseId={id}
        yearId={yearId}
        personId={personId}
        referrals={referrals}
        closed={closed}
        onChanged={reload}
      />
      <CaseFiles caseId={id} files={files} closed={closed} onChanged={reload} />
      <CaseShares caseId={id} closed={closed} />
      {closed && closedReason && <p className="notice">Closed: {closedReason}</p>}
      {error && (
        <p className="notice" role="alert">
          {error}
        </p>
      )}
      {!closed && (
        <>
          <Field label="Add a note" hint="Notes cannot be edited or removed.">
            {(p) => <input {...p} value={note} maxLength={4000} onChange={(e) => setNote(e.target.value)} />}
          </Field>
          <p className="form__actions">
            <Button
              variant="primary"
              busy={busy}
              disabled={note.trim().length < 2}
              onClick={() =>
                void run(() =>
                  apiRequest(session, `/api/v1/support-cases/${id}/notes`, {
                    method: 'POST',
                    body: { body: note.trim() },
                  }),
                )
              }
            >
              Add note
            </Button>{' '}
            {summary.status === 'OPEN' && (
              <Button busy={busy} onClick={() => void change('MONITORING')}>
                Start monitoring
              </Button>
            )}{' '}
            {summary.status === 'MONITORING' && (
              <Button busy={busy} onClick={() => void change('OPEN')}>
                Back to open
              </Button>
            )}{' '}
            <Button variant="quiet" onClick={() => setClosing(!closing)}>
              Close case
            </Button>
          </p>
          {closing && (
            <>
              <Field label="Why is it being closed?" hint="At least 5 characters. Closing is final." required>
                {(p) => (
                  <input {...p} value={reason} maxLength={500} onChange={(e) => setReason(e.target.value)} />
                )}
              </Field>
              <p className="form__actions">
                <Button
                  variant="primary"
                  busy={busy}
                  disabled={reason.trim().length < 5}
                  onClick={() => void change('CLOSED')}
                >
                  Confirm closing
                </Button>
              </p>
            </>
          )}
        </>
      )}
    </div>
  );
}

const GOAL_LABEL = { OPEN: 'Open', MET: 'Met', DROPPED: 'Dropped' } as const;

/** The plan: what the case is trying to achieve. A goal is never edited; it ends once as met or dropped. */
function Goals({
  caseId,
  goals,
  closed,
  onChanged,
}: {
  caseId: string;
  goals: SupportGoal[];
  closed: boolean;
  onChanged: () => void;
}) {
  const session = useApiSession();
  const [text, setText] = useState('');
  const [target, setTarget] = useState('');
  const [ending, setEnding] = useState<string | null>(null);
  const [note, setNote] = useState('');
  const [error, setError] = useState<string | null>(null);

  async function send(path: string, body: unknown) {
    setError(null);
    try {
      await apiRequest(session, path, { method: 'POST', body });
      setText('');
      setTarget('');
      setEnding(null);
      setNote('');
      onChanged();
    } catch (e) {
      setError(message(e));
    }
  }

  return (
    <>
      <h3>Plan</h3>
      {goals.length === 0 ? (
        <p className="muted">No goals yet.</p>
      ) : (
        <ul className="plain-list" aria-label="Goals">
          {goals.map((g) => (
            <li key={g.id}>
              <p>
                {g.goal}{' '}
                <StatusBadge tone={g.status === 'OPEN' ? 'info' : g.status === 'MET' ? 'success' : 'neutral'}>
                  {GOAL_LABEL[g.status]}
                </StatusBadge>{' '}
                {g.targetOn && <span className="muted">by {g.targetOn}</span>}{' '}
                {g.overdue && <StatusBadge tone="warning">Past its date</StatusBadge>}
              </p>
              {g.outcomeNote && <p className="muted">{g.outcomeNote}</p>}
              {g.status === 'OPEN' && !closed && (
                <>
                  {ending === g.id ? (
                    <>
                      <Field label="How did it end?" hint="Required (5 characters or more) to drop a goal.">
                        {(p) => (
                          <input
                            {...p}
                            value={note}
                            maxLength={500}
                            onChange={(e) => setNote(e.target.value)}
                          />
                        )}
                      </Field>
                      <p className="form__actions">
                        <Button
                          onClick={() =>
                            void send(`/api/v1/support-goals/${g.id}/end`, {
                              status: 'MET',
                              note: note.trim() || undefined,
                            })
                          }
                        >
                          Mark as met
                        </Button>{' '}
                        <Button
                          disabled={note.trim().length < 5}
                          onClick={() =>
                            void send(`/api/v1/support-goals/${g.id}/end`, {
                              status: 'DROPPED',
                              note: note.trim(),
                            })
                          }
                        >
                          Drop this goal
                        </Button>{' '}
                        <Button variant="quiet" onClick={() => setEnding(null)}>
                          Cancel
                        </Button>
                      </p>
                    </>
                  ) : (
                    <Button variant="quiet" onClick={() => setEnding(g.id)}>{`End goal: ${g.goal}`}</Button>
                  )}
                </>
              )}
            </li>
          ))}
        </ul>
      )}
      {error && <p role="alert">{error}</p>}
      {!closed && (
        <div className="form form--inline">
          <Field label="New goal" hint="5 to 300 characters. It cannot be edited later.">
            {(p) => <input {...p} value={text} maxLength={300} onChange={(e) => setText(e.target.value)} />}
          </Field>
          <Field label="Aim to reach it by" hint="Optional">
            {(p) => <input {...p} type="date" value={target} onChange={(e) => setTarget(e.target.value)} />}
          </Field>
          <Button
            disabled={text.trim().length < 5}
            onClick={() =>
              void send(`/api/v1/support-cases/${caseId}/goals`, {
                goal: text.trim(),
                targetOn: target || undefined,
              })
            }
          >
            Add goal
          </Button>
        </div>
      )}
    </>
  );
}
