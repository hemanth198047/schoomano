import { useState, type FormEvent } from 'react';
import { ApiError, apiRequest } from '../api/client';
import { useApiSession } from '../app/session';
import { Button } from '../components/Button';
import { Field } from '../components/Field';
import { formatPaise, rupeesToPaise } from '../lib/format';

/** M17: the yearly fee of a transport route, set by the campus and invoiced to the students on it by the finance office. */
export function RouteFee({
  routeId,
  routeName,
  feePaise,
  canSet,
  canBill,
  yearId,
  today,
  onChanged,
}: {
  routeId: string;
  routeName: string;
  feePaise: number;
  canSet: boolean;
  canBill: boolean;
  yearId: string;
  today?: string;
  onChanged: () => void;
}) {
  const session = useApiSession();
  const [fee, setFee] = useState(feePaise ? String(feePaise / 100) : '');
  const [dueOn, setDueOn] = useState(
    () => today ?? new Date(Date.now() + 5.5 * 3600 * 1000).toISOString().slice(0, 10),
  );
  const [busy, setBusy] = useState(false);
  const [problem, setProblem] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);

  async function save(e: FormEvent) {
    e.preventDefault();
    const paise = fee.trim() === '' ? 0 : rupeesToPaise(fee);
    if (paise === null) {
      setProblem('Enter the fee in rupees, for example 1500 or 1500.50.');
      return;
    }
    setBusy(true);
    setProblem(null);
    setNotice(null);
    try {
      await apiRequest(session, `/api/v1/routes/${routeId}/fee`, {
        method: 'PUT',
        body: { feePaise: paise },
      });
      setNotice('Fee saved.');
      onChanged();
    } catch (err) {
      setProblem(err instanceof ApiError ? err.detail : 'The fee could not be saved.');
    } finally {
      setBusy(false);
    }
  }

  async function invoice() {
    setBusy(true);
    setProblem(null);
    setNotice(null);
    try {
      const r = await apiRequest<{ invoiced: number; alreadyInvoiced: number; totalPaise: number }>(
        session,
        `/api/v1/routes/${routeId}/invoices`,
        { method: 'POST', body: { academicYearId: yearId, dueOn } },
      );
      setNotice(
        `Invoiced ${r.invoiced} ${r.invoiced === 1 ? 'student' : 'students'} (${formatPaise(r.totalPaise)}); ${r.alreadyInvoiced} already invoiced.`,
      );
      onChanged();
    } catch (err) {
      setProblem(err instanceof ApiError ? err.detail : 'The fee could not be invoiced.');
    } finally {
      setBusy(false);
    }
  }

  return (
    <section aria-label={`Fee of ${routeName}`}>
      <h3>Fee</h3>
      <p>{feePaise > 0 ? `${formatPaise(feePaise)} per student` : 'No fee'}</p>
      {problem && <p role="alert">{problem}</p>}
      {notice && <p role="status">{notice}</p>}
      {canSet && (
        <form className="form form--inline" onSubmit={save} aria-label={`Set the fee of ${routeName}`}>
          <Field
            label={`Fee in rupees for ${routeName}`}
            hint="Leave empty for no fee. Fixed once students are invoiced."
          >
            {(p) => <input {...p} inputMode="decimal" value={fee} onChange={(e) => setFee(e.target.value)} />}
          </Field>
          <Button type="submit" busy={busy}>
            Save fee
          </Button>
        </form>
      )}
      {canBill && feePaise > 0 && (
        <div className="form form--inline">
          <Field label={`Fee due on for ${routeName}`}>
            {(p) => <input {...p} type="date" value={dueOn} onChange={(e) => setDueOn(e.target.value)} />}
          </Field>
          <Button busy={busy} onClick={() => void invoice()}>
            Invoice students
          </Button>
        </div>
      )}
    </section>
  );
}
