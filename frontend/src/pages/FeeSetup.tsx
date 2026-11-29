import { useState, type FormEvent } from 'react';
import { ApiError, apiRequest } from '../api/client';
import type { StudentPage } from '../api/types';
import { useApiSession } from '../app/session';
import { useApiResource } from '../app/useApiResource';
import { Button } from '../components/Button';
import { Field } from '../components/Field';
import { ErrorState, LoadingState } from '../components/States';
import { rupeesToPaise } from '../lib/format';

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
