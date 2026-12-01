import { useState, type FormEvent } from 'react';
import { ApiError, apiRequest } from '../api/client';
import type {
  AcademicStructure,
  FeeConcession,
  GradePlan,
  LateFeeRule,
  OverdueInvoice,
  StudentPage,
} from '../api/types';
import { useApiSession } from '../app/session';
import { useApiResource } from '../app/useApiResource';
import { Button } from '../components/Button';
import { Field } from '../components/Field';
import { ErrorState, LoadingState } from '../components/States';
import { formatDate, formatPaise, rupeesToPaise } from '../lib/format';

interface FeeHead {
  id: string;
  code: string;
  name: string;
  status: string;
}

const oops = (e: unknown) => (e instanceof ApiError ? e.detail : 'Something went wrong.');

/** Fee heads (the kinds of charge a campus raises) and issuing one invoice to one child. */
export function FeeHeads({ campusId }: { campusId: string }) {
  const session = useApiSession();
  const [heads, reload] = useApiResource<FeeHead[]>(`/api/v1/campuses/${campusId}/fee-heads`);
  const [code, setCode] = useState('');
  const [name, setName] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const validCode = /^[A-Z0-9-]{2,16}$/.test(code);

  async function add(e: FormEvent) {
    e.preventDefault();
    if (!validCode || name.trim().length < 2)
      return setError('Enter a code (capitals, digits or dashes) and a name.');
    setBusy(true);
    setError(null);
    try {
      await apiRequest(session, `/api/v1/campuses/${campusId}/fee-heads`, {
        method: 'POST',
        body: { code, name: name.trim() },
      });
      setCode('');
      setName('');
      reload();
    } catch (x) {
      setError(oops(x));
    } finally {
      setBusy(false);
    }
  }

  return (
    <div>
      <h3>Fee heads</h3>
      {heads.status === 'loading' && <LoadingState label="Loading fee heads" />}
      {heads.status === 'error' && <ErrorState error={heads.error} onRetry={reload} />}
      {heads.status === 'ready' && heads.data.length === 0 && <p className="muted">No fee heads yet.</p>}
      {heads.status === 'ready' && heads.data.length > 0 && (
        <ul className="plain-list">
          {heads.data.map((h) => (
            <li key={h.id}>
              <strong>{h.code}</strong> · {h.name}
            </li>
          ))}
        </ul>
      )}
      <form className="form" onSubmit={add} noValidate aria-label="Add a fee head">
        <Field label="Fee head code" hint="Capitals, digits or dashes, like TUITION." required>
          {(p) => (
            <input
              {...p}
              value={code}
              maxLength={16}
              onChange={(e) => setCode(e.target.value.toUpperCase())}
            />
          )}
        </Field>
        <Field label="Fee head name" required>
          {(p) => <input {...p} value={name} maxLength={80} onChange={(e) => setName(e.target.value)} />}
        </Field>
        {error && <p role="alert">{error}</p>}
        <div className="form__actions">
          <Button type="submit" variant="primary" busy={busy}>
            Add fee head
          </Button>
        </div>
      </form>
    </div>
  );
}

export function IssueToChild({ yearId, campusId }: { yearId: string; campusId: string }) {
  const session = useApiSession();
  const [heads] = useApiResource<FeeHead[]>(`/api/v1/campuses/${campusId}/fee-heads`);
  const [q, setQ] = useState('');
  const [search, setSearch] = useState('');
  const [found] = useApiResource<StudentPage>(
    search.length >= 2
      ? `/api/v1/academic-years/${yearId}/students?limit=8&q=${encodeURIComponent(search)}`
      : null,
  );
  const [child, setChild] = useState<{ id: string; name: string } | null>(null);
  const [head, setHead] = useState('');
  const [description, setDescription] = useState('');
  const [amount, setAmount] = useState('');
  const [dueOn, setDueOn] = useState('');
  const [busy, setBusy] = useState(false);
  const [message, setMessage] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const paise = rupeesToPaise(amount);
  const ready = child !== null && description.trim().length >= 2 && paise !== null && dueOn !== '';

  async function submit(e: FormEvent) {
    e.preventDefault();
    if (!child || paise === null) return;
    setBusy(true);
    setMessage(null);
    setError(null);
    try {
      const inv = await apiRequest<{ number: string }>(session, `/api/v1/academic-years/${yearId}/invoices`, {
        method: 'POST',
        body: {
          studentId: child.id,
          dueOn,
          lines: [{ feeHeadId: head || undefined, description: description.trim(), amountPaise: paise }],
        },
      });
      setMessage(`Issued ${inv.number} to ${child.name}.`);
      setChild(null);
      setDescription('');
      setAmount('');
    } catch (x) {
      setError(oops(x));
    } finally {
      setBusy(false);
    }
  }

  return (
    <div>
      <h3>Issue an invoice to one child</h3>
      <form
        className="form form--inline"
        onSubmit={(e) => {
          e.preventDefault();
          setSearch(q.trim());
        }}
        aria-label="Child search"
      >
        <Field label="Find a child" hint="Name or school number, at least 2 letters.">
          {(p) => <input {...p} value={q} onChange={(e) => setQ(e.target.value)} />}
        </Field>
        <Button type="submit">Search</Button>
      </form>
      {found.status === 'ready' && !child && (
        <ul className="plain-list" aria-label="Matching children">
          {found.data.students.length === 0 && <li className="muted">Nobody matches.</li>}
          {found.data.students.map((s) => (
            <li key={s.id}>
              <Button variant="quiet" onClick={() => setChild({ id: s.id, name: s.displayName })}>
                {`Choose ${s.displayName}`}
              </Button>{' '}
              <span className="muted">{[s.gradeName, s.sectionCode].filter(Boolean).join(' ')}</span>
            </li>
          ))}
        </ul>
      )}
      {child && (
        <p>
          Invoice for <strong>{child.name}</strong>{' '}
          <Button variant="quiet" onClick={() => setChild(null)}>
            Change
          </Button>
        </p>
      )}
      <form className="form" onSubmit={submit} noValidate aria-label="Issue an invoice to one child">
        {heads.status === 'ready' && heads.data.length > 0 && (
          <Field label="Fee head (optional)">
            {(p) => (
              <select
                {...p}
                value={head}
                onChange={(e) => {
                  setHead(e.target.value);
                  const h = heads.data.find((x) => x.id === e.target.value);
                  if (h && description.trim() === '') setDescription(h.name);
                }}
              >
                <option value="">None</option>
                {heads.data.map((h) => (
                  <option key={h.id} value={h.id}>
                    {`${h.code} · ${h.name}`}
                  </option>
                ))}
              </select>
            )}
          </Field>
        )}
        <Field label="Invoice line description" required>
          {(p) => (
            <input
              {...p}
              value={description}
              maxLength={120}
              onChange={(e) => setDescription(e.target.value)}
            />
          )}
        </Field>
        <Field label="Invoice amount (₹)" required>
          {(p) => (
            <input {...p} inputMode="decimal" value={amount} onChange={(e) => setAmount(e.target.value)} />
          )}
        </Field>
        <Field label="Invoice due date" required>
          {(p) => <input {...p} type="date" value={dueOn} onChange={(e) => setDueOn(e.target.value)} />}
        </Field>
        {error && <p role="alert">{error}</p>}
        {message && <p role="status">{message}</p>}
        <div className="form__actions">
          <Button type="submit" variant="primary" busy={busy} disabled={!ready}>
            Issue invoice
          </Button>
        </div>
      </form>
    </div>
  );
}

/** What each grade is normally charged this year. A plan raises nothing; "Issue invoices to a class" can start from it. */
export function FeePlans({
  yearId,
  campusId,
  structure,
  onChanged,
}: {
  yearId: string;
  campusId: string;
  structure: AcademicStructure;
  onChanged: () => void;
}) {
  const session = useApiSession();
  const [heads] = useApiResource<FeeHead[]>(`/api/v1/campuses/${campusId}/fee-heads`);
  const [plans, reload] = useApiResource<GradePlan[]>(`/api/v1/academic-years/${yearId}/fee-plans`);
  const grades = structure.programmes.flatMap((p) => p.grades);
  const [gradeId, setGradeId] = useState('');
  const [rows, setRows] = useState<{ headId: string; amount: string }[]>([]);
  const [message, setMessage] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const parsed = rows.map((r) => ({ headId: r.headId, paise: rupeesToPaise(r.amount) }));
  const valid =
    gradeId !== '' &&
    parsed.every((r) => r.headId !== '' && r.paise !== null) &&
    new Set(parsed.map((r) => r.headId)).size === parsed.length;

  function choose(id: string) {
    setGradeId(id);
    setMessage(null);
    setError(null);
    const existing = plans.status === 'ready' ? plans.data.find((p) => p.gradeLevelId === id) : undefined;
    setRows(
      (existing?.lines ?? []).map((l) => ({ headId: l.feeHeadId, amount: String(l.amountPaise / 100) })),
    );
  }

  async function save() {
    setMessage(null);
    setError(null);
    try {
      await apiRequest(session, `/api/v1/academic-years/${yearId}/grades/${gradeId}/fee-plan`, {
        method: 'PUT',
        body: { lines: parsed.map((r) => ({ feeHeadId: r.headId, amountPaise: r.paise })) },
      });
      setMessage('Plan saved.');
      reload();
      onChanged();
    } catch (x) {
      setError(oops(x));
    }
  }

  const active = heads.status === 'ready' ? heads.data.filter((h) => h.status === 'ACTIVE') : [];
  return (
    <div>
      <h3>Fee plans</h3>
      {plans.status === 'ready' && plans.data.length > 0 && (
        <ul className="plain-list" aria-label="Fee plans">
          {plans.data.map((p) => (
            <li key={p.gradeLevelId}>
              <strong>{p.grade}</strong>:{' '}
              {p.lines.map((l) => `${l.head} ${formatPaise(l.amountPaise)}`).join(', ')}
            </li>
          ))}
        </ul>
      )}
      <div className="form">
        <Field label="Plan for grade">
          {(p) => (
            <select {...p} value={gradeId} onChange={(e) => choose(e.target.value)}>
              <option value="">Choose a grade</option>
              {grades.map((g) => (
                <option key={g.id} value={g.id}>
                  {g.name}
                </option>
              ))}
            </select>
          )}
        </Field>
        {gradeId !== '' &&
          rows.map((r, i) => (
            <div key={i} className="form form--inline">
              <Field label={`Fee head ${i + 1}`}>
                {(p) => (
                  <select
                    {...p}
                    value={r.headId}
                    onChange={(e) =>
                      setRows(rows.map((x, j) => (j === i ? { ...x, headId: e.target.value } : x)))
                    }
                  >
                    <option value="">Choose a fee head</option>
                    {active.map((h) => (
                      <option key={h.id} value={h.id}>
                        {h.name}
                      </option>
                    ))}
                  </select>
                )}
              </Field>
              <Field label={`Amount ${i + 1} (₹)`}>
                {(p) => (
                  <input
                    {...p}
                    inputMode="decimal"
                    value={r.amount}
                    onChange={(e) =>
                      setRows(rows.map((x, j) => (j === i ? { ...x, amount: e.target.value } : x)))
                    }
                  />
                )}
              </Field>
              <Button variant="quiet" onClick={() => setRows(rows.filter((_, j) => j !== i))}>
                Remove line {i + 1}
              </Button>
            </div>
          ))}
        {gradeId !== '' && rows.length < 10 && (
          <Button variant="quiet" onClick={() => setRows([...rows, { headId: '', amount: '' }])}>
            Add a fee head to the plan
          </Button>
        )}
        {gradeId !== '' && (
          <Button variant="primary" disabled={!valid} onClick={() => void save()}>
            Save plan
          </Button>
        )}
        {message && <p role="status">{message}</p>}
        {error && <p role="alert">{error}</p>}
      </div>
    </div>
  );
}

/** A concession lowers what one child is charged in this year. It applies to invoices issued from then on, and ends when ended. */
export function Concessions({ yearId, campusId }: { yearId: string; campusId: string }) {
  const session = useApiSession();
  const [heads] = useApiResource<FeeHead[]>(`/api/v1/campuses/${campusId}/fee-heads`);
  const [q, setQ] = useState('');
  const [search, setSearch] = useState('');
  const [found] = useApiResource<StudentPage>(
    search.length >= 2
      ? `/api/v1/academic-years/${yearId}/students?limit=8&q=${encodeURIComponent(search)}`
      : null,
  );
  const [child, setChild] = useState<{ id: string; name: string } | null>(null);
  const [list, reload] = useApiResource<FeeConcession[]>(
    child ? `/api/v1/academic-years/${yearId}/students/${child.id}/fee-concessions` : null,
  );
  const [head, setHead] = useState('');
  const [kind, setKind] = useState<'PERCENT' | 'FIXED'>('PERCENT');
  const [value, setValue] = useState('');
  const [reason, setReason] = useState('');
  const [message, setMessage] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const percent =
    /^\d{1,3}$/.test(value) && Number(value) >= 1 && Number(value) <= 100 ? Number(value) : null;
  const fixed = rupeesToPaise(value);
  const ready =
    child !== null && reason.trim().length >= 5 && (kind === 'PERCENT' ? percent !== null : fixed !== null);

  async function add() {
    if (!child) return;
    setMessage(null);
    setError(null);
    try {
      await apiRequest(session, `/api/v1/academic-years/${yearId}/students/${child.id}/fee-concessions`, {
        method: 'POST',
        body: {
          feeHeadId: head || undefined,
          kind,
          percent: kind === 'PERCENT' ? percent : undefined,
          amountPaise: kind === 'FIXED' ? fixed : undefined,
          reason: reason.trim(),
        },
      });
      setMessage('Concession added. It applies to invoices issued from now on.');
      setValue('');
      setReason('');
      reload();
    } catch (x) {
      setError(oops(x));
    }
  }

  async function end(id: string) {
    setMessage(null);
    setError(null);
    try {
      await apiRequest(session, `/api/v1/fee-concessions/${id}/end`, { method: 'POST' });
      setMessage('Concession ended. Invoices already issued are unchanged.');
      reload();
    } catch (x) {
      setError(oops(x));
    }
  }

  return (
    <div>
      <h3>Concessions</h3>
      <form
        className="form form--inline"
        onSubmit={(e) => {
          e.preventDefault();
          setSearch(q.trim());
        }}
        aria-label="Concession child search"
      >
        <Field label="Find a child for a concession" hint="Name or school number, at least 2 letters.">
          {(p) => <input {...p} value={q} onChange={(e) => setQ(e.target.value)} />}
        </Field>
        <Button type="submit">Search</Button>
      </form>
      {found.status === 'ready' && !child && (
        <ul className="plain-list" aria-label="Children for a concession">
          {found.data.students.map((st) => (
            <li key={st.id}>
              <Button variant="quiet" onClick={() => setChild({ id: st.id, name: st.displayName })}>
                {`Concessions for ${st.displayName}`}
              </Button>
            </li>
          ))}
        </ul>
      )}
      {child && (
        <>
          <p>
            Concessions for <strong>{child.name}</strong>{' '}
            <Button variant="quiet" onClick={() => setChild(null)}>
              Change child
            </Button>
          </p>
          {list.status === 'ready' && list.data.length === 0 && <p className="muted">None yet.</p>}
          {list.status === 'ready' && list.data.length > 0 && (
            <ul className="plain-list" aria-label="Concessions">
              {list.data.map((c) => (
                <li key={c.id}>
                  {c.kind === 'PERCENT' ? `${c.percent}%` : formatPaise(c.amountPaise ?? 0)} off{' '}
                  {c.head ?? 'every fee head'}, {c.reason} <span className="muted">({c.by})</span>{' '}
                  {c.endedAt ? (
                    <span className="muted">ended</span>
                  ) : (
                    <Button variant="quiet" onClick={() => void end(c.id)}>
                      {`End concession: ${c.reason}`}
                    </Button>
                  )}
                </li>
              ))}
            </ul>
          )}
          <div className="form">
            <Field label="Applies to">
              {(p) => (
                <select {...p} value={head} onChange={(e) => setHead(e.target.value)}>
                  <option value="">Every fee head</option>
                  {heads.status === 'ready' &&
                    heads.data
                      .filter((h) => h.status === 'ACTIVE')
                      .map((h) => (
                        <option key={h.id} value={h.id}>
                          {h.name}
                        </option>
                      ))}
                </select>
              )}
            </Field>
            <Field label="Kind of concession">
              {(p) => (
                <select {...p} value={kind} onChange={(e) => setKind(e.target.value as 'PERCENT' | 'FIXED')}>
                  <option value="PERCENT">A percentage</option>
                  <option value="FIXED">A fixed amount</option>
                </select>
              )}
            </Field>
            <Field label={kind === 'PERCENT' ? 'Percentage off (1 to 100)' : 'Amount off (₹)'}>
              {(p) => (
                <input {...p} inputMode="decimal" value={value} onChange={(e) => setValue(e.target.value)} />
              )}
            </Field>
            <Field label="Reason" hint="At least 5 characters. Kept with the concession.">
              {(p) => (
                <input {...p} value={reason} maxLength={200} onChange={(e) => setReason(e.target.value)} />
              )}
            </Field>
            <Button variant="primary" disabled={!ready} onClick={() => void add()}>
              Add concession
            </Button>
          </div>
        </>
      )}
      {message && <p role="status">{message}</p>}
      {error && <p role="alert">{error}</p>}
    </div>
  );
}

/** A flat late fee: set it for the campus, see what is overdue, and charge it once per overdue invoice. */
export function LateFees({ yearId, campusId }: { yearId: string; campusId: string }) {
  const session = useApiSession();
  const [heads] = useApiResource<FeeHead[]>(`/api/v1/campuses/${campusId}/fee-heads`);
  const [state, reloadRule] = useApiResource<{ rule: LateFeeRule | null }>(
    `/api/v1/campuses/${campusId}/fee-late-rule`,
  );
  const rule = state.status === 'ready' ? state.data.rule : null;
  const [due, reloadDue] = useApiResource<OverdueInvoice[]>(
    rule ? `/api/v1/academic-years/${yearId}/late-fees` : null,
  );
  const [head, setHead] = useState('');
  const [grace, setGrace] = useState('7');
  const [amount, setAmount] = useState('');
  const [message, setMessage] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const paise = rupeesToPaise(amount);
  const graceDays = /^\d{1,2}$/.test(grace) ? Number(grace) : null;

  async function save() {
    setMessage(null);
    setError(null);
    try {
      await apiRequest(session, `/api/v1/campuses/${campusId}/fee-late-rule`, {
        method: 'PUT',
        body: { feeHeadId: head, graceDays, amountPaise: paise },
      });
      setMessage('Late fee saved.');
      reloadRule();
      reloadDue();
    } catch (x) {
      setError(oops(x));
    }
  }
  async function remove() {
    setMessage(null);
    setError(null);
    try {
      await apiRequest(session, `/api/v1/campuses/${campusId}/fee-late-rule`, { method: 'DELETE' });
      setMessage('Late fee removed.');
      reloadRule();
    } catch (x) {
      setError(oops(x));
    }
  }
  async function charge() {
    setMessage(null);
    setError(null);
    try {
      const r = await apiRequest<{ charged: number; totalPaise: number }>(
        session,
        `/api/v1/academic-years/${yearId}/late-fees`,
        { method: 'POST' },
      );
      setMessage(
        r.charged === 0
          ? 'Nothing was overdue.'
          : `Charged ${r.charged} late ${r.charged === 1 ? 'fee' : 'fees'}, ${formatPaise(r.totalPaise)} in all.`,
      );
      reloadDue();
    } catch (x) {
      setError(oops(x));
    }
  }

  return (
    <div>
      <h3>Late fees</h3>
      {state.status === 'loading' && <LoadingState label="Loading the late fee" />}
      {state.status === 'error' && <ErrorState error={state.error} onRetry={reloadRule} />}
      {rule && (
        <p>
          Charge <strong>{formatPaise(rule.amountPaise)}</strong> ({rule.head}) once an invoice is{' '}
          {rule.graceDays} {rule.graceDays === 1 ? 'day' : 'days'} past due.{' '}
          <Button variant="quiet" onClick={() => void remove()}>
            Remove the late fee
          </Button>
        </p>
      )}
      {state.status === 'ready' && (
        <div className="form form--inline">
          <Field label="Late fee head">
            {(p) => (
              <select {...p} value={head} onChange={(e) => setHead(e.target.value)}>
                <option value="">Choose a head</option>
                {heads.status === 'ready' &&
                  heads.data
                    .filter((h) => h.status === 'ACTIVE')
                    .map((h) => (
                      <option key={h.id} value={h.id}>
                        {h.name}
                      </option>
                    ))}
              </select>
            )}
          </Field>
          <Field label="Days of grace" hint="0 to 60">
            {(p) => (
              <input {...p} value={grace} inputMode="numeric" onChange={(e) => setGrace(e.target.value)} />
            )}
          </Field>
          <Field label="Late fee (₹)">
            {(p) => (
              <input {...p} value={amount} inputMode="decimal" onChange={(e) => setAmount(e.target.value)} />
            )}
          </Field>
          <Button
            variant="primary"
            disabled={!head || paise === null || graceDays === null}
            onClick={() => void save()}
          >
            Save late fee
          </Button>
        </div>
      )}
      {rule && due.status === 'ready' && (
        <>
          {due.data.length === 0 ? (
            <p className="muted">No invoices are overdue for a late fee.</p>
          ) : (
            <>
              <ul className="plain-list" aria-label="Overdue invoices">
                {due.data.map((d) => (
                  <li key={d.invoiceId}>
                    {d.number}, {d.studentName}, due {formatDate(d.dueOn)}, {formatPaise(d.outstandingPaise)}{' '}
                    unpaid
                  </li>
                ))}
              </ul>
              <Button variant="primary" onClick={() => void charge()}>
                {`Charge ${due.data.length} late ${due.data.length === 1 ? 'fee' : 'fees'}`}
              </Button>
            </>
          )}
        </>
      )}
      {message && <p role="status">{message}</p>}
      {error && (
        <p className="notice" role="alert">
          {error}
        </p>
      )}
    </div>
  );
}
