import { useState } from 'react';
import { ApiError, apiRequest } from '../api/client';
import type { BankReconciliation, ConsolidatedFinance, Ledger } from '../api/types';
import { useApiSession } from '../app/session';
import { useApiResource } from '../app/useApiResource';
import { Button } from '../components/Button';
import { Field } from '../components/Field';
import { StatusBadge } from '../components/StatusBadge';
import { formatDay, formatPaise } from '../lib/format';
import { csvCell } from './InsightsExtras';

const message = (e: unknown) => (e instanceof ApiError ? e.detail : 'Something went wrong. Try again.');
const todayIst = () => new Date().toLocaleDateString('en-CA', { timeZone: 'Asia/Kolkata' });

export interface ParsedLine {
  onDate: string;
  description: string;
  amountPaise: number;
  reference?: string;
}

/**
 * Bank statement lines pasted as `date, description, amount, reference` (one per row, comma or tab separated, amounts in rupees,
 * a minus sign for money out). Returns the lines and the numbers of the rows that could not be read.
 */
export function parseStatement(text: string): { lines: ParsedLine[]; bad: number[] } {
  const lines: ParsedLine[] = [];
  const bad: number[] = [];
  text.split(/\r?\n/).forEach((raw, i) => {
    if (raw.trim() === '') return;
    const parts = raw.split(/\t|,(?=(?:[^"]*"[^"]*")*[^"]*$)/).map((p) => p.trim().replace(/^"|"$/g, ''));
    const m = /^(\d{4}-\d{2}-\d{2})$/.exec(parts[0] ?? '');
    const amt = /^(-)?[₹\s]*(\d{1,9})(?:\.(\d{1,2}))?$/.exec(
      (parts[2] ?? '').replace(/,/g, '').replace(/\s/g, ''),
    );
    if (!m || !parts[1] || !amt) {
      if (i === 0 && !m) return; // a header row
      bad.push(i + 1);
      return;
    }
    const paise = Number(amt[2]) * 100 + Number((amt[3] ?? '').padEnd(2, '0') || '0');
    if (paise === 0) {
      bad.push(i + 1);
      return;
    }
    lines.push({
      onDate: m[1] ?? '',
      description: parts[1].slice(0, 200),
      amountPaise: amt[1] ? -paise : paise,
      ...(parts[3] ? { reference: parts[3].slice(0, 100) } : {}),
    });
  });
  return { lines, bad };
}

/** B174: the ledger read from recorded money, totals across campuses, and bank statement matching. */
export function BooksPanel({ campusId }: { campusId: string }) {
  const [from, setFrom] = useState(`${todayIst().slice(0, 8)}01`);
  const [to, setTo] = useState(todayIst());
  const valid = from <= to;
  return (
    <section aria-labelledby="books-h">
      <h2 id="books-h">Books and bank</h2>
      <div className="form form--inline">
        <Field label="Books from">
          {(p) => <input {...p} type="date" value={from} onChange={(e) => setFrom(e.target.value)} />}
        </Field>
        <Field label="Books to">
          {(p) => <input {...p} type="date" value={to} onChange={(e) => setTo(e.target.value)} />}
        </Field>
      </div>
      {!valid && <p role="alert">Choose a range that starts before it ends.</p>}
      {valid && <LedgerView campusId={campusId} from={from} to={to} />}
      {valid && <Consolidated from={from} to={to} />}
      {valid && <Bank campusId={campusId} from={from} to={to} />}
    </section>
  );
}

function LedgerView({ campusId, from, to }: { campusId: string; from: string; to: string }) {
  const [ledger] = useApiResource<Ledger>(`/api/v1/campuses/${campusId}/ledger?from=${from}&to=${to}`);
  if (ledger.status === 'loading') return <p className="muted">Loading…</p>;
  if (ledger.status === 'error') return <p role="alert">{message(ledger.error)}</p>;
  const l = ledger.data;
  if (!Array.isArray(l.entries)) return null;
  function save() {
    const rows: (string | number | null)[][] = [
      ['Date', 'Account', 'Direction', 'Amount (paise)', 'Reference', 'Details'],
      ...l.entries.map((e) => [e.on, e.account, e.direction, e.amountPaise, e.reference, e.text]),
    ];
    const blob = new Blob([rows.map((r) => r.map(csvCell).join(',')).join('\r\n')], { type: 'text/csv' });
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url;
    a.download = `ledger-${l.from}-to-${l.to}.csv`;
    a.click();
    URL.revokeObjectURL(url);
  }
  return (
    <div>
      <h3>Ledger</h3>
      <p>
        In <strong>{formatPaise(l.inPaise)}</strong>, out <strong>{formatPaise(l.outPaise)}</strong>, net{' '}
        <strong>{formatPaise(l.netPaise)}</strong>.
      </p>
      {l.accounts.length > 0 && (
        <table>
          <caption>By account</caption>
          <thead>
            <tr>
              <th scope="col">Account</th>
              <th scope="col">In</th>
              <th scope="col">Out</th>
            </tr>
          </thead>
          <tbody>
            {l.accounts.map((a) => (
              <tr key={a.account}>
                <th scope="row">{a.account}</th>
                <td>{formatPaise(a.inPaise)}</td>
                <td>{formatPaise(a.outPaise)}</td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
      {l.entries.length > 0 ? (
        <>
          <table>
            <caption>Every movement of money in this range</caption>
            <thead>
              <tr>
                <th scope="col">Day</th>
                <th scope="col">Account</th>
                <th scope="col">Details</th>
                <th scope="col">Amount</th>
                <th scope="col">Bank</th>
              </tr>
            </thead>
            <tbody>
              {l.entries.map((e) => (
                <tr key={e.id}>
                  <th scope="row">{formatDay(e.on)}</th>
                  <td>{e.account}</td>
                  <td>
                    {e.text} {e.reference}
                  </td>
                  <td>
                    {e.direction === 'OUT' ? '-' : ''}
                    {formatPaise(e.amountPaise)}
                  </td>
                  <td>
                    {e.matched ? (
                      <StatusBadge tone="success">Matched</StatusBadge>
                    ) : (
                      <span className="muted">Not matched</span>
                    )}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
          <p>
            <Button variant="quiet" onClick={save}>
              Download the ledger (CSV)
            </Button>
          </p>
        </>
      ) : (
        <p className="muted">No money was recorded in this range.</p>
      )}
    </div>
  );
}

function Consolidated({ from, to }: { from: string; to: string }) {
  const [data] = useApiResource<ConsolidatedFinance>(`/api/v1/finance/consolidated?from=${from}&to=${to}`);
  if (data.status !== 'ready' || !Array.isArray(data.data.campuses) || data.data.campuses.length < 2)
    return null;
  const c = data.data;
  return (
    <div>
      <h3>All campuses</h3>
      <table>
        <caption>Money in and out by campus</caption>
        <thead>
          <tr>
            <th scope="col">Campus</th>
            <th scope="col">In</th>
            <th scope="col">Out</th>
            <th scope="col">Net</th>
          </tr>
        </thead>
        <tbody>
          {c.campuses.map((x) => (
            <tr key={x.campusId}>
              <th scope="row">{x.campus}</th>
              <td>{formatPaise(x.inPaise)}</td>
              <td>{formatPaise(x.outPaise)}</td>
              <td>{formatPaise(x.netPaise)}</td>
            </tr>
          ))}
          <tr>
            <th scope="row">Total</th>
            <td>{formatPaise(c.inPaise)}</td>
            <td>{formatPaise(c.outPaise)}</td>
            <td>{formatPaise(c.netPaise)}</td>
          </tr>
        </tbody>
      </table>
    </div>
  );
}

function Bank({ campusId, from, to }: { campusId: string; from: string; to: string }) {
  const session = useApiSession();
  const [rec, reload] = useApiResource<BankReconciliation>(
    `/api/v1/campuses/${campusId}/bank-reconciliation?from=${from}&to=${to}`,
  );
  const [text, setText] = useState('');
  const [notice, setNotice] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const parsed = parseStatement(text);

  async function act(fn: () => Promise<unknown>) {
    setError(null);
    try {
      await fn();
      reload();
    } catch (e) {
      setError(message(e));
    }
  }
  const data = rec.status === 'ready' && Array.isArray(rec.data.lines) ? rec.data : null;
  return (
    <div>
      <h3>Bank statement</h3>
      <p className="muted">
        Paste statement rows as: date (2026-11-21), description, amount in rupees (minus for money out),
        reference. Lines already added are skipped.
      </p>
      <Field label="Statement rows">
        {(p) => <textarea {...p} rows={4} value={text} onChange={(e) => setText(e.target.value)} />}
      </Field>
      {parsed.bad.length > 0 && <p role="alert">Could not read row {parsed.bad.join(', ')}.</p>}
      <Button
        variant="quiet"
        disabled={parsed.lines.length === 0 || parsed.bad.length > 0}
        onClick={() =>
          void act(async () => {
            const r = await apiRequest<{ added: number; skipped: number }>(
              session,
              `/api/v1/campuses/${campusId}/bank-lines`,
              {
                method: 'POST',
                body: { lines: parsed.lines.slice(0, 500) },
              },
            );
            setNotice(`Added ${r.added} lines, skipped ${r.skipped} already there.`);
            setText('');
          })
        }
      >
        Add statement lines
      </Button>
      {notice && <p role="status">{notice}</p>}
      {error && <p role="alert">{error}</p>}
      {data && data.lines.length > 0 && (
        <>
          <p>
            {data.unmatchedLines} bank lines and {data.unmatchedEntries} recorded movements are not matched
            yet.
          </p>
          <table>
            <caption>Bank lines in this range</caption>
            <thead>
              <tr>
                <th scope="col">Day</th>
                <th scope="col">Description</th>
                <th scope="col">Amount</th>
                <th scope="col">Matched to</th>
              </tr>
            </thead>
            <tbody>
              {data.lines.map((l) => (
                <tr key={l.id}>
                  <th scope="row">{formatDay(l.onDate)}</th>
                  <td>
                    {l.description} {l.reference}
                  </td>
                  <td>
                    {formatPaise(Math.abs(l.amountPaise))}
                    {l.amountPaise < 0 ? ' out' : ' in'}
                  </td>
                  <td>
                    {l.matchedKind ? (
                      <>
                        {l.matchedText}{' '}
                        <Button
                          variant="quiet"
                          onClick={() =>
                            void act(() =>
                              apiRequest(session, `/api/v1/bank-lines/${l.id}/unmatch`, { method: 'POST' }),
                            )
                          }
                        >
                          {`Unmatch ${l.description}`}
                        </Button>
                      </>
                    ) : l.suggestions.length > 0 ? (
                      l.suggestions.map((s) => (
                        <Button
                          key={s.id}
                          variant="quiet"
                          onClick={() =>
                            void act(() =>
                              apiRequest(session, `/api/v1/bank-lines/${l.id}/match`, {
                                method: 'POST',
                                body: { kind: s.kind, id: s.id },
                              }),
                            )
                          }
                        >
                          {`Match ${l.description} to ${s.text}`}
                        </Button>
                      ))
                    ) : (
                      <span className="muted">No record of that amount</span>
                    )}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </>
      )}
    </div>
  );
}
