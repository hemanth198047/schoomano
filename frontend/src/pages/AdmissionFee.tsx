import { useState } from 'react';
import { ApiError, apiRequest } from '../api/client';
import type { AdmissionFee as Fee } from '../api/types';
import { useApiSession } from '../app/session';
import { useApiResource } from '../app/useApiResource';
import { Button } from '../components/Button';
import { Field } from '../components/Field';
import { formatDay, formatPaise, rupeesToPaise } from '../lib/format';

const METHODS = { CASH: 'Cash', UPI: 'UPI', CARD: 'Card', CHEQUE: 'Cheque', OTHER: 'Other' } as const;
const message = (e: unknown) => (e instanceof ApiError ? e.detail : 'Something went wrong. Try again.');

/** B168: the application fee of one application, behind a button so lists stay light. */
export function FeeToggle({
  applicationId,
  childName,
  canManage,
}: {
  applicationId: string;
  childName: string;
  canManage: boolean;
}) {
  const [open, setOpen] = useState(false);
  return (
    <div>
      <Button variant="quiet" onClick={() => setOpen(!open)} aria-expanded={open}>
        {`Application fee for ${childName}`}
      </Button>
      {open && <FeePanel applicationId={applicationId} childName={childName} canManage={canManage} />}
    </div>
  );
}

function FeePanel({
  applicationId,
  childName,
  canManage,
}: {
  applicationId: string;
  childName: string;
  canManage: boolean;
}) {
  const session = useApiSession();
  const base = `/api/v1/admissions/${applicationId}/fee`;
  const [fee, reload] = useApiResource<Fee>(base);
  const [amount, setAmount] = useState('');
  const [method, setMethod] = useState<keyof typeof METHODS>('CASH');
  const [reference, setReference] = useState('');
  const [reason, setReason] = useState('');
  const [error, setError] = useState<string | null>(null);
  const paise = rupeesToPaise(amount);

  async function act(path: string, init: { method: string; body?: unknown }) {
    setError(null);
    try {
      await apiRequest(session, path, init);
      reload();
    } catch (e) {
      setError(message(e));
    }
  }
  const current = fee.status === 'ready' ? fee.data : null;
  return (
    <div>
      {fee.status === 'loading' && <p className="muted">Loading…</p>}
      {fee.status === 'error' && !(fee.error instanceof ApiError && fee.error.status === 404) && (
        <p role="alert">{message(fee.error)}</p>
      )}
      {current && (
        <p>
          Fee {formatPaise(current.amountPaise)}:{' '}
          {current.status === 'DUE'
            ? 'due'
            : current.status === 'PAID'
              ? `paid by ${METHODS[current.method as keyof typeof METHODS] ?? current.method}${current.reference ? ` (${current.reference})` : ''}${current.closedOn ? ` on ${formatDay(current.closedOn)}` : ''}`
              : `waived: ${current.waiveReason ?? ''}`}
        </p>
      )}
      {error && <p role="alert">{error}</p>}
      {canManage && (!current || current.status === 'DUE') && (
        <div className="form form--inline" role="group" aria-label={`Set the fee for ${childName}`}>
          <Field label="Fee amount (₹)">
            {(p) => (
              <input {...p} inputMode="decimal" value={amount} onChange={(e) => setAmount(e.target.value)} />
            )}
          </Field>
          <Button
            disabled={paise === null || paise < 100}
            onClick={() => void act(base, { method: 'PUT', body: { amountPaise: paise } })}
          >
            {current ? 'Change fee' : 'Set fee'}
          </Button>
        </div>
      )}
      {canManage && current?.status === 'DUE' && (
        <>
          <div className="form form--inline" role="group" aria-label={`Record payment for ${childName}`}>
            <Field label="Paid by">
              {(p) => (
                <select
                  {...p}
                  value={method}
                  onChange={(e) => setMethod(e.target.value as keyof typeof METHODS)}
                >
                  {Object.entries(METHODS).map(([k, v]) => (
                    <option key={k} value={k}>
                      {v}
                    </option>
                  ))}
                </select>
              )}
            </Field>
            <Field label="Reference" hint="Optional">
              {(p) => (
                <input
                  {...p}
                  value={reference}
                  maxLength={80}
                  onChange={(e) => setReference(e.target.value)}
                />
              )}
            </Field>
            <Button
              onClick={() =>
                void act(`${base}/paid`, {
                  method: 'POST',
                  body: { method, reference: reference.trim() || undefined },
                })
              }
            >
              Record payment
            </Button>
          </div>
          <div className="form form--inline" role="group" aria-label={`Waive the fee for ${childName}`}>
            <Field label="Reason to waive" hint="At least 5 characters">
              {(p) => (
                <input {...p} value={reason} maxLength={300} onChange={(e) => setReason(e.target.value)} />
              )}
            </Field>
            <Button
              variant="quiet"
              disabled={reason.trim().length < 5}
              onClick={() => void act(`${base}/waive`, { method: 'POST', body: { reason: reason.trim() } })}
            >
              Waive fee
            </Button>
          </div>
        </>
      )}
    </div>
  );
}
