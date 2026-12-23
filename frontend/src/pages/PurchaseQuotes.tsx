import { useState } from 'react';
import { ApiError, apiRequest } from '../api/client';
import type { PurchaseOrder, PurchaseQuote, Vendor } from '../api/types';
import { useApiSession } from '../app/session';
import { useApiResource } from '../app/useApiResource';
import { Button } from '../components/Button';
import { Field } from '../components/Field';
import { StatusBadge } from '../components/StatusBadge';
import { formatDay, formatPaise, rupeesToPaise } from '../lib/format';

const message = (e: unknown) => (e instanceof ApiError ? e.detail : 'Something went wrong. Try again.');

/** B173: quotes side by side for a request that waits, and the purchase order once it is approved. */
export function PurchaseQuotes({
  requestId,
  title,
  status,
  vendors,
  canChoose,
  canAdd,
}: {
  requestId: string;
  title: string;
  status: string;
  vendors: Vendor[];
  canChoose: boolean;
  canAdd: boolean;
}) {
  const [open, setOpen] = useState(false);
  const [orderOpen, setOrderOpen] = useState(false);
  const decided = status === 'APPROVED' || status === 'PAID';
  if (status === 'REJECTED' || status === 'CANCELLED') return null;
  return (
    <div>
      <Button variant="quiet" onClick={() => setOpen(!open)} aria-expanded={open}>
        {`Quotes for ${title}`}
      </Button>
      {decided && (
        <Button variant="quiet" onClick={() => setOrderOpen(!orderOpen)} aria-expanded={orderOpen}>
          {`Purchase order for ${title}`}
        </Button>
      )}
      {open && (
        <Quotes
          requestId={requestId}
          vendors={vendors}
          canChoose={canChoose}
          canAdd={canAdd && status === 'SUBMITTED'}
          open={status === 'SUBMITTED'}
        />
      )}
      {orderOpen && <OrderDocument requestId={requestId} />}
    </div>
  );
}

function Quotes({
  requestId,
  vendors,
  canChoose,
  canAdd,
  open,
}: {
  requestId: string;
  vendors: Vendor[];
  canChoose: boolean;
  canAdd: boolean;
  open: boolean;
}) {
  const session = useApiSession();
  const path = `/api/v1/purchase-requests/${requestId}/quotes`;
  const [list, reload] = useApiResource<PurchaseQuote[]>(path);
  const [vendorId, setVendorId] = useState('');
  const [rupees, setRupees] = useState('');
  const [days, setDays] = useState('');
  const [note, setNote] = useState('');
  const [reasonFor, setReasonFor] = useState<string | null>(null);
  const [reason, setReason] = useState('');
  const [error, setError] = useState<string | null>(null);
  const paise = rupeesToPaise(rupees);
  const vendor = vendorId || vendors[0]?.id || '';

  async function act(fn: () => Promise<unknown>) {
    setError(null);
    try {
      await fn();
      reload();
    } catch (e) {
      setError(message(e));
    }
  }
  if (list.status === 'loading') return <p className="muted">Loading…</p>;
  if (list.status === 'error') return <p role="alert">{message(list.error)}</p>;
  const quotes = Array.isArray(list.data) ? list.data : [];
  const chosen = quotes.some((q) => q.chosen);
  return (
    <div>
      {error && <p role="alert">{error}</p>}
      {quotes.length === 0 ? (
        <p className="muted">No quotes yet.</p>
      ) : (
        <table>
          <caption>Quotes, cheapest first</caption>
          <thead>
            <tr>
              <th scope="col">Vendor</th>
              <th scope="col">Amount</th>
              <th scope="col">Delivery</th>
              <th scope="col">Note</th>
              <th scope="col">Status</th>
            </tr>
          </thead>
          <tbody>
            {quotes.map((q) => (
              <tr key={q.id}>
                <th scope="row">{q.vendor}</th>
                <td>
                  {formatPaise(q.amountPaise)}{' '}
                  {q.cheapest && <StatusBadge tone="success">Cheapest</StatusBadge>}
                </td>
                <td>{q.deliveryDays === null ? '' : `${q.deliveryDays} days`}</td>
                <td>{q.note}</td>
                <td>
                  {q.chosen ? (
                    <>
                      <StatusBadge tone="info">Chosen</StatusBadge> {q.chosenReason}
                    </>
                  ) : open && canChoose && !chosen ? (
                    reasonFor === q.id ? (
                      <span>
                        {!q.cheapest && (
                          <Field label={`Why ${q.vendor}`}>
                            {(p) => (
                              <input
                                {...p}
                                value={reason}
                                maxLength={300}
                                onChange={(e) => setReason(e.target.value)}
                              />
                            )}
                          </Field>
                        )}
                        <Button
                          variant="primary"
                          disabled={!q.cheapest && reason.trim().length < 5}
                          onClick={() =>
                            void act(async () => {
                              await apiRequest(session, `/api/v1/quotes/${q.id}/choose`, {
                                method: 'POST',
                                body: { reason: q.cheapest ? undefined : reason.trim() },
                              });
                              setReasonFor(null);
                              setReason('');
                            })
                          }
                        >
                          {`Confirm ${q.vendor}`}
                        </Button>
                      </span>
                    ) : (
                      <Button variant="quiet" onClick={() => setReasonFor(q.id)}>
                        {`Choose ${q.vendor}`}
                      </Button>
                    )
                  ) : (
                    open &&
                    canAdd &&
                    !q.chosen && (
                      <Button
                        variant="quiet"
                        onClick={() =>
                          void act(() => apiRequest(session, `/api/v1/quotes/${q.id}`, { method: 'DELETE' }))
                        }
                      >
                        {`Remove quote from ${q.vendor}`}
                      </Button>
                    )
                  )}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
      {canAdd && vendors.length > 0 && (
        <div className="form form--inline" role="group" aria-label="Add a quote">
          <Field label="Quote from">
            {(p) => (
              <select {...p} value={vendor} onChange={(e) => setVendorId(e.target.value)}>
                {vendors.map((v) => (
                  <option key={v.id} value={v.id}>
                    {v.name}
                  </option>
                ))}
              </select>
            )}
          </Field>
          <Field label="Quoted amount (rupees)">
            {(p) => (
              <input {...p} inputMode="decimal" value={rupees} onChange={(e) => setRupees(e.target.value)} />
            )}
          </Field>
          <Field label="Delivery (days)">
            {(p) => (
              <input {...p} inputMode="numeric" value={days} onChange={(e) => setDays(e.target.value)} />
            )}
          </Field>
          <Field label="Quote note">
            {(p) => <input {...p} value={note} maxLength={300} onChange={(e) => setNote(e.target.value)} />}
          </Field>
          <Button
            variant="quiet"
            disabled={paise === null || vendor === '' || (days !== '' && !/^\d{1,3}$/.test(days))}
            onClick={() =>
              void act(async () => {
                await apiRequest(session, path, {
                  method: 'POST',
                  body: {
                    vendorId: vendor,
                    amountPaise: paise,
                    deliveryDays: days === '' ? undefined : Number(days),
                    note: note.trim() || undefined,
                  },
                });
                setRupees('');
                setDays('');
                setNote('');
              })
            }
          >
            Add quote
          </Button>
        </div>
      )}
    </div>
  );
}

function OrderDocument({ requestId }: { requestId: string }) {
  const [order] = useApiResource<PurchaseOrder>(`/api/v1/purchase-requests/${requestId}/order`);
  if (order.status === 'loading') return <p className="muted">Loading…</p>;
  if (order.status === 'error') return <p role="alert">{message(order.error)}</p>;
  const o = order.data;
  return (
    <div className="payslip">
      <h3>Purchase order {o.number}</h3>
      <p>
        {o.campus}. Raised {formatDay(o.requestedOn)} by {o.requestedBy}
        {o.approvedBy ? `, approved by ${o.approvedBy}` : ''}.
      </p>
      <table>
        <caption>Order {o.number}</caption>
        <tbody>
          <tr>
            <th scope="row">Vendor</th>
            <td>
              {o.vendor ?? 'Not named'} {o.vendorContact}
            </td>
          </tr>
          <tr>
            <th scope="row">For</th>
            <td>
              {o.title}
              {o.description ? `, ${o.description}` : ''}
            </td>
          </tr>
          <tr>
            <th scope="row">Budget</th>
            <td>{o.category}</td>
          </tr>
          <tr>
            <th scope="row">Amount</th>
            <td>
              <strong>{formatPaise(o.amountPaise)}</strong>
            </td>
          </tr>
          {o.deliveryDays !== null && (
            <tr>
              <th scope="row">Delivery</th>
              <td>Within {o.deliveryDays} days</td>
            </tr>
          )}
        </tbody>
      </table>
      <p className="no-print">
        <Button variant="quiet" onClick={() => window.print()}>
          Print this order
        </Button>
      </p>
    </div>
  );
}
