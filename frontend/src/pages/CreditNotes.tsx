import { useState, type FormEvent } from 'react';
import { ApiError, apiRequest } from '../api/client';
import { useApiSession } from '../app/session';
import { Button } from '../components/Button';
import { Field } from '../components/Field';
import { formatPaise, rupeesToPaise } from '../lib/format';

interface Credit {
  number: string;
  amountPaise: number;
  reason: string;
  by: string;
}

const message = (e: unknown) => (e instanceof ApiError ? e.detail : 'Something went wrong. Try again.');

/** M14 credit notes: lower what is owed on an open invoice (a waiver or a correction). The lines stay as issued. */
export function CreditNotes({
  invoiceId,
  open,
  credits,
  manage,
  onDone,
}: {
  invoiceId: string;
  open: boolean;
  credits: Credit[];
  manage: boolean;
  onDone: () => void;
}) {
  const session = useApiSession();
  const [show, setShow] = useState(false);
  const [amount, setAmount] = useState('');
  const [reason, setReason] = useState('');
  const [problem, setProblem] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const paise = rupeesToPaise(amount);

  async function raise(e: FormEvent) {
    e.preventDefault();
    if (paise === null || reason.trim().length < 5) return;
    setBusy(true);
    setProblem(null);
    try {
      await apiRequest(session, `/api/v1/invoices/${invoiceId}/credit-notes`, {
        method: 'POST',
        body: { amountPaise: paise, reason: reason.trim() },
      });
      setShow(false);
      setAmount('');
      setReason('');
      onDone();
    } catch (x) {
      setProblem(message(x));
    } finally {
      setBusy(false);
    }
  }

  if (credits.length === 0 && !(manage && open)) return null;
  return (
    <div>
      {credits.length > 0 && (
        <ul className="plain-list" aria-label="Credit notes">
          {credits.map((c) => (
            <li
              key={c.number}
            >{`${c.number}: credit of ${formatPaise(c.amountPaise)} — ${c.reason} (${c.by})`}</li>
          ))}
        </ul>
      )}
      {manage && open && !show && (
        <Button variant="secondary" onClick={() => setShow(true)}>
          Raise a credit note
        </Button>
      )}
      {manage && open && show && (
        <form className="form" onSubmit={raise} aria-label="Raise a credit note" noValidate>
          {problem && <p role="alert">{problem}</p>}
          <Field label="Credit amount (₹)" required>
            {(p) => (
              <input {...p} inputMode="decimal" value={amount} onChange={(e) => setAmount(e.target.value)} />
            )}
          </Field>
          <Field
            label="Why the credit"
            hint="At least 5 characters. It is kept with the credit note."
            required
          >
            {(p) => (
              <input {...p} value={reason} maxLength={200} onChange={(e) => setReason(e.target.value)} />
            )}
          </Field>
          <div className="form__actions">
            <Button type="submit" busy={busy} disabled={paise === null || reason.trim().length < 5}>
              Save credit note
            </Button>
            <Button variant="secondary" onClick={() => setShow(false)}>
              Cancel
            </Button>
          </div>
        </form>
      )}
    </div>
  );
}
