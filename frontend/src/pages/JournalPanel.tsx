import { useState } from 'react';
import { ApiError, apiRequest } from '../api/client';
import type { GlAccount, JournalEntry, TrialBalance } from '../api/types';
import { useApiSession } from '../app/session';
import { useApiResource } from '../app/useApiResource';
import { Button } from '../components/Button';
import { Field } from '../components/Field';
import { formatDay, formatPaise, rupeesToPaise } from '../lib/format';

const message = (e: unknown) => (e instanceof ApiError ? e.detail : 'Something went wrong. Try again.');
const todayIst = () => new Date().toLocaleDateString('en-CA', { timeZone: 'Asia/Kolkata' });

/** B203: the campus's chart of accounts, its double-entry journal (mistakes are reversed, never edited) and a trial balance. */
export function JournalPanel({ campusId }: { campusId: string }) {
  const [from, setFrom] = useState(`${todayIst().slice(0, 8)}01`);
  const [to, setTo] = useState(todayIst());
  const [rev, setRev] = useState(0);
  const [chart, reloadChart] = useApiResource<GlAccount[]>(`/api/v1/campuses/${campusId}/chart-of-accounts`);
  const valid = from <= to;
  const refresh = () => setRev((n) => n + 1);
  return (
    <section aria-labelledby="journal-h">
      <h2 id="journal-h">Journal and accounts</h2>
      {chart.status === 'loading' && <p className="muted">Loading…</p>}
      {chart.status === 'error' && <p role="alert">{message(chart.error)}</p>}
      {chart.status === 'ready' && Array.isArray(chart.data) && (
        <>
          <Accounts campusId={campusId} accounts={chart.data} onChanged={reloadChart} />
          {chart.data.length >= 2 && <NewEntry campusId={campusId} accounts={chart.data} onSaved={refresh} />}
          <div className="form form--inline">
            <Field label="Journal from">
              {(p) => <input {...p} type="date" value={from} onChange={(e) => setFrom(e.target.value)} />}
            </Field>
            <Field label="Journal to">
              {(p) => <input {...p} type="date" value={to} onChange={(e) => setTo(e.target.value)} />}
            </Field>
          </div>
          {!valid && <p role="alert">Choose a range that starts before it ends.</p>}
          {valid && <Entries key={`e${rev}`} campusId={campusId} from={from} to={to} onChanged={refresh} />}
          {valid && <Trial key={`t${rev}`} campusId={campusId} from={from} to={to} />}
        </>
      )}
    </section>
  );
}

function Accounts({
  campusId,
  accounts,
  onChanged,
}: {
  campusId: string;
  accounts: GlAccount[];
  onChanged: () => void;
}) {
  const session = useApiSession();
  const [code, setCode] = useState('');
  const [name, setName] = useState('');
  const [type, setType] = useState('EXPENSE');
  const [error, setError] = useState<string | null>(null);
  async function run(fn: () => Promise<unknown>) {
    setError(null);
    try {
      await fn();
      onChanged();
    } catch (e) {
      setError(message(e));
    }
  }
  return (
    <div>
      <h3>Chart of accounts</h3>
      {accounts.length === 0 ? (
        <p>
          <Button
            variant="quiet"
            onClick={() =>
              void run(() =>
                apiRequest(session, `/api/v1/campuses/${campusId}/chart-of-accounts/standard`, {
                  method: 'POST',
                  body: {},
                }),
              )
            }
          >
            Load the usual accounts
          </Button>
        </p>
      ) : (
        <ul className="plain-list" aria-label="Accounts">
          {accounts.map((a) => (
            <li key={a.id}>
              {a.code} {a.name}{' '}
              <span className="muted">
                {a.type.toLowerCase()}
                {a.active ? '' : ', switched off'}
              </span>{' '}
              <Button
                variant="quiet"
                onClick={() =>
                  void run(() =>
                    apiRequest(session, `/api/v1/chart-of-accounts/${a.id}`, {
                      method: 'PUT',
                      body: { name: a.name, active: !a.active },
                    }),
                  )
                }
              >{`${a.active ? 'Switch off' : 'Switch on'} ${a.name}`}</Button>
            </li>
          ))}
        </ul>
      )}
      <div className="form form--inline">
        <Field label="Account code" hint="Digits or capital letters">
          {(p) => <input {...p} value={code} onChange={(e) => setCode(e.target.value.toUpperCase())} />}
        </Field>
        <Field label="Account name">
          {(p) => <input {...p} value={name} onChange={(e) => setName(e.target.value)} />}
        </Field>
        <Field label="Account type">
          {(p) => (
            <select {...p} value={type} onChange={(e) => setType(e.target.value)}>
              <option value="ASSET">Asset</option>
              <option value="LIABILITY">Liability</option>
              <option value="EQUITY">Equity</option>
              <option value="INCOME">Income</option>
              <option value="EXPENSE">Expense</option>
            </select>
          )}
        </Field>
        <Button
          disabled={code.trim() === '' || name.trim().length < 2}
          onClick={() =>
            void run(async () => {
              await apiRequest(session, `/api/v1/campuses/${campusId}/chart-of-accounts`, {
                method: 'POST',
                body: { code: code.trim(), name: name.trim(), type },
              });
              setCode('');
              setName('');
            })
          }
        >
          Add account
        </Button>
      </div>
      {error && <p role="alert">{error}</p>}
    </div>
  );
}

interface Row {
  accountId: string;
  debit: string;
  credit: string;
}

function NewEntry({
  campusId,
  accounts,
  onSaved,
}: {
  campusId: string;
  accounts: GlAccount[];
  onSaved: () => void;
}) {
  const session = useApiSession();
  const open = accounts.filter((a) => a.active);
  const blank = (): Row => ({ accountId: open[0]?.id ?? '', debit: '', credit: '' });
  const [on, setOn] = useState(todayIst());
  const [memo, setMemo] = useState('');
  const [rows, setRows] = useState<Row[]>([blank(), blank()]);
  const [error, setError] = useState<string | null>(null);
  const set = (i: number, patch: Partial<Row>) =>
    setRows((r) => r.map((x, j) => (j === i ? { ...x, ...patch } : x)));
  const parsed = rows.map((r) => ({
    accountId: r.accountId,
    debitPaise: r.debit.trim() === '' ? 0 : (rupeesToPaise(r.debit) ?? -1),
    creditPaise: r.credit.trim() === '' ? 0 : (rupeesToPaise(r.credit) ?? -1),
  }));
  const debit = parsed.reduce((s, l) => s + Math.max(l.debitPaise, 0), 0);
  const credit = parsed.reduce((s, l) => s + Math.max(l.creditPaise, 0), 0);
  async function save() {
    setError(null);
    if (parsed.some((l) => l.debitPaise < 0 || l.creditPaise < 0 || l.debitPaise > 0 === l.creditPaise > 0)) {
      setError('Each line needs one amount, either a debit or a credit.');
      return;
    }
    if (debit !== credit) {
      setError('Debits and credits must be equal.');
      return;
    }
    try {
      await apiRequest(session, `/api/v1/campuses/${campusId}/journal`, {
        method: 'POST',
        body: { on, memo: memo.trim(), lines: parsed },
      });
      setMemo('');
      setRows([blank(), blank()]);
      onSaved();
    } catch (e) {
      setError(message(e));
    }
  }
  return (
    <div>
      <h3>New journal entry</h3>
      <div className="form form--inline">
        <Field label="Entry date">
          {(p) => <input {...p} type="date" value={on} onChange={(e) => setOn(e.target.value)} />}
        </Field>
        <Field label="Entry memo">
          {(p) => <input {...p} value={memo} onChange={(e) => setMemo(e.target.value)} />}
        </Field>
      </div>
      {rows.map((r, i) => (
        <div className="form form--inline" key={i}>
          <Field label={`Line ${i + 1} account`}>
            {(p) => (
              <select {...p} value={r.accountId} onChange={(e) => set(i, { accountId: e.target.value })}>
                {open.map((a) => (
                  <option key={a.id} value={a.id}>{`${a.code} ${a.name}`}</option>
                ))}
              </select>
            )}
          </Field>
          <Field label={`Line ${i + 1} debit (rupees)`}>
            {(p) => (
              <input
                {...p}
                inputMode="decimal"
                value={r.debit}
                onChange={(e) => set(i, { debit: e.target.value, credit: '' })}
              />
            )}
          </Field>
          <Field label={`Line ${i + 1} credit (rupees)`}>
            {(p) => (
              <input
                {...p}
                inputMode="decimal"
                value={r.credit}
                onChange={(e) => set(i, { credit: e.target.value, debit: '' })}
              />
            )}
          </Field>
        </div>
      ))}
      <p className="muted">{`Debits ${formatPaise(debit)}, credits ${formatPaise(credit)}.`}</p>
      {rows.length < 20 && (
        <Button variant="quiet" onClick={() => setRows((r) => [...r, blank()])}>
          Add a line
        </Button>
      )}{' '}
      <Button disabled={memo.trim().length < 2} onClick={() => void save()}>
        Post entry
      </Button>
      {error && <p role="alert">{error}</p>}
    </div>
  );
}

function Entries({
  campusId,
  from,
  to,
  onChanged,
}: {
  campusId: string;
  from: string;
  to: string;
  onChanged: () => void;
}) {
  const session = useApiSession();
  const [entries] = useApiResource<JournalEntry[]>(
    `/api/v1/campuses/${campusId}/journal?from=${from}&to=${to}`,
  );
  const [error, setError] = useState<string | null>(null);
  async function reverse(id: string) {
    setError(null);
    try {
      await apiRequest(session, `/api/v1/journal-entries/${id}/reverse`, { method: 'POST' });
      onChanged();
    } catch (e) {
      setError(message(e));
    }
  }
  if (entries.status !== 'ready' || !Array.isArray(entries.data)) return null;
  return (
    <div>
      <h3>Journal</h3>
      {entries.data.length === 0 ? (
        <p className="muted">No entries in this range.</p>
      ) : (
        <ul className="plain-list" aria-label="Journal entries">
          {entries.data.map((e) => (
            <li key={e.id}>
              <strong>{e.memo}</strong>{' '}
              <span className="muted">
                {formatDay(e.on)}
                {e.reverses ? ', a reversal' : ''}
                {e.reversedBy ? ', reversed' : ''}
              </span>
              <ul>
                {e.lines.map((l, i) => (
                  <li key={i}>
                    {l.code} {l.name}:{' '}
                    {l.debitPaise > 0
                      ? `debit ${formatPaise(l.debitPaise)}`
                      : `credit ${formatPaise(l.creditPaise)}`}
                  </li>
                ))}
              </ul>
              {!e.reverses && !e.reversedBy && (
                <Button variant="quiet" onClick={() => void reverse(e.id)}>{`Reverse ${e.memo}`}</Button>
              )}
            </li>
          ))}
        </ul>
      )}
      {error && <p role="alert">{error}</p>}
    </div>
  );
}

function Trial({ campusId, from, to }: { campusId: string; from: string; to: string }) {
  const [t] = useApiResource<TrialBalance>(
    `/api/v1/campuses/${campusId}/trial-balance?from=${from}&to=${to}`,
  );
  if (t.status !== 'ready' || !Array.isArray(t.data.rows)) return null;
  return (
    <div>
      <h3>Trial balance</h3>
      <table>
        <caption>{t.data.balanced ? 'Debits equal credits' : 'Debits and credits differ'}</caption>
        <thead>
          <tr>
            <th scope="col">Account</th>
            <th scope="col">Debit</th>
            <th scope="col">Credit</th>
          </tr>
        </thead>
        <tbody>
          {t.data.rows.map((r) => (
            <tr key={r.code}>
              <th scope="row">{`${r.code} ${r.name}`}</th>
              <td>{formatPaise(r.debitPaise)}</td>
              <td>{formatPaise(r.creditPaise)}</td>
            </tr>
          ))}
          <tr>
            <th scope="row">Total</th>
            <td>{formatPaise(t.data.debitPaise)}</td>
            <td>{formatPaise(t.data.creditPaise)}</td>
          </tr>
        </tbody>
      </table>
    </div>
  );
}
