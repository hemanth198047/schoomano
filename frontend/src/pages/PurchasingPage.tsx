import { useState } from 'react';
import { AttachedFiles } from '../components/AttachedFiles';
import { PurchaseQuotes } from './PurchaseQuotes';
import { ApiError, apiRequest } from '../api/client';
import type {
  WorkflowChain,
  AcademicStructure,
  AcademicYear,
  Budget,
  Campus,
  Me,
  PurchaseRequest,
  PurchaseStatus,
  Vendor,
} from '../api/types';
import { useApiSession } from '../app/session';
import { useApiResource } from '../app/useApiResource';
import { Button } from '../components/Button';
import { Field } from '../components/Field';
import { PageHeader } from '../components/PageHeader';
import { EmptyState, ErrorState, LoadingState } from '../components/States';
import { StatusBadge } from '../components/StatusBadge';
import { formatPaise, rupeesToPaise } from '../lib/format';

const has = (me: Me, ...keys: string[]) => me.roles.some((r) => keys.includes(r.roleKey));
export const canRaise = (me: Me) => has(me, 'teacher', 'campus_admin', 'principal', 'finance_officer');
export const canSetBudgets = (me: Me) => has(me, 'finance_officer', 'principal', 'group_admin');
export const canApprove = (me: Me) => has(me, 'campus_admin', 'principal');
export const canPay = (me: Me) => has(me, 'finance_officer');
export const canSeePurchasing = (me: Me) => canRaise(me) || canSetBudgets(me);

const STATUS: Record<PurchaseStatus, string> = {
  SUBMITTED: 'Waiting for approval',
  APPROVED: 'Approved',
  REJECTED: 'Rejected',
  CANCELLED: 'Cancelled',
  PAID: 'Paid',
};
const message = (e: unknown) => (e instanceof ApiError ? e.detail : 'Something went wrong. Try again.');

export function PurchasingPage({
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
  const allowed = canSeePurchasing(me);
  const [structure] = useApiResource<AcademicStructure>(
    allowed && campusId !== null ? `/api/v1/campuses/${campusId}/academic-structure` : null,
  );
  return (
    <>
      <PageHeader
        title="Purchasing"
        lead="Budgets, purchase requests and vendor payments. Someone other than the requester approves a request, and approval stops at the budget."
      />
      {!allowed ? (
        <EmptyState title="Not available">
          <p>Purchasing is for school staff.</p>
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
          {structure.status === 'ready' && (!structure.data.year || campusId === null) && (
            <EmptyState title="No academic year yet" />
          )}
          {structure.status === 'ready' && structure.data.year && campusId !== null && (
            <Body
              key={structure.data.year.id}
              me={me}
              campusId={campusId}
              yearId={structure.data.year.id}
              years={structure.data.years}
            />
          )}
        </>
      )}
    </>
  );
}

function Body({
  me,
  campusId,
  yearId,
  years,
}: {
  me: Me;
  campusId: string;
  yearId: string;
  years: AcademicYear[];
}) {
  const [budgets, reloadBudgets] = useApiResource<Budget[]>(`/api/v1/academic-years/${yearId}/budgets`);
  const [requests, reloadRequests] = useApiResource<PurchaseRequest[]>(
    `/api/v1/academic-years/${yearId}/purchase-requests`,
  );
  const [vendors, reloadVendors] = useApiResource<Vendor[]>(`/api/v1/campuses/${campusId}/vendors`);
  const [chains] = useApiResource<WorkflowChain[]>(`/api/v1/campuses/${campusId}/workflow-chains`);
  const refresh = () => {
    reloadBudgets();
    reloadRequests();
  };
  return (
    <>
      <section aria-labelledby="budgets-h">
        <h2 id="budgets-h">Budgets</h2>
        {budgets.status === 'loading' && <LoadingState label="Loading budgets" />}
        {budgets.status === 'error' && <ErrorState error={budgets.error} onRetry={reloadBudgets} />}
        {budgets.status === 'ready' &&
          (budgets.data.length === 0 ? (
            <EmptyState title="No budgets yet" />
          ) : (
            <ul className="plain-list">
              {budgets.data.map((b) => (
                <li key={b.id}>
                  <strong>{b.category}</strong>: {formatPaise(b.committedPaise)} approved of{' '}
                  {formatPaise(b.amountPaise)} ({formatPaise(b.amountPaise - b.committedPaise)} left),{' '}
                  {formatPaise(b.paidPaise)} paid
                </li>
              ))}
            </ul>
          ))}
        {canSetBudgets(me) && <BudgetForm yearId={yearId} onSaved={reloadBudgets} />}
        {canSetBudgets(me) && (
          <BudgetCarryOver
            yearId={yearId}
            others={years.filter((y) => y.id !== yearId)}
            onDone={reloadBudgets}
          />
        )}
        {canSetBudgets(me) && (
          <VendorForm
            campusId={campusId}
            vendors={vendors.status === 'ready' ? vendors.data : []}
            onSaved={reloadVendors}
          />
        )}
      </section>
      {canRaise(me) && budgets.status === 'ready' && (
        <Raise
          yearId={yearId}
          budgets={budgets.data}
          vendors={vendors.status === 'ready' ? vendors.data : []}
          chains={chains.status === 'ready' ? chains.data.filter((c) => c.status === 'PUBLISHED') : []}
          onSaved={refresh}
        />
      )}
      <section aria-labelledby="requests-h">
        <h2 id="requests-h">Requests</h2>
        {requests.status === 'loading' && <LoadingState label="Loading requests" />}
        {requests.status === 'error' && <ErrorState error={requests.error} onRetry={reloadRequests} />}
        {requests.status === 'ready' &&
          (requests.data.length === 0 ? (
            <EmptyState title="No requests" />
          ) : (
            <ul className="plain-list">
              {requests.data.map((r) => (
                <RequestRow
                  key={r.id}
                  me={me}
                  r={r}
                  vendors={vendors.status === 'ready' ? vendors.data : []}
                  onChanged={refresh}
                />
              ))}
            </ul>
          ))}
      </section>
    </>
  );
}

function BudgetForm({ yearId, onSaved }: { yearId: string; onSaved: () => void }) {
  const session = useApiSession();
  const [category, setCategory] = useState('');
  const [amount, setAmount] = useState('');
  const [error, setError] = useState<string | null>(null);
  const paise = rupeesToPaise(amount);
  async function save() {
    setError(null);
    try {
      await apiRequest(session, `/api/v1/academic-years/${yearId}/budgets`, {
        method: 'PUT',
        body: { category: category.trim(), amountPaise: paise },
      });
      setCategory('');
      setAmount('');
      onSaved();
    } catch (e) {
      setError(message(e));
    }
  }
  return (
    <div>
      <h3>Set a budget</h3>
      <div className="form form--inline">
        <Field label="Budget category">
          {(p) => <input {...p} value={category} onChange={(e) => setCategory(e.target.value)} />}
        </Field>
        <Field label="Budget amount (₹)">
          {(p) => (
            <input {...p} inputMode="decimal" value={amount} onChange={(e) => setAmount(e.target.value)} />
          )}
        </Field>
      </div>
      {error && (
        <p className="notice" role="alert">
          {error}
        </p>
      )}
      <p className="form__actions">
        <Button disabled={category.trim().length < 2 || paise === null} onClick={() => void save()}>
          Save budget
        </Button>
      </p>
    </div>
  );
}

function VendorForm({
  campusId,
  vendors,
  onSaved,
}: {
  campusId: string;
  vendors: Vendor[];
  onSaved: () => void;
}) {
  const session = useApiSession();
  const [name, setName] = useState('');
  const [error, setError] = useState<string | null>(null);
  async function add() {
    setError(null);
    try {
      await apiRequest(session, `/api/v1/campuses/${campusId}/vendors`, {
        method: 'POST',
        body: { name: name.trim() },
      });
      setName('');
      onSaved();
    } catch (e) {
      setError(message(e));
    }
  }
  return (
    <div>
      <h3>Add a vendor</h3>
      <div className="form form--inline">
        <Field label="Vendor name">
          {(p) => <input {...p} value={name} onChange={(e) => setName(e.target.value)} />}
        </Field>
      </div>
      {error && (
        <p className="notice" role="alert">
          {error}
        </p>
      )}
      <p className="form__actions">
        <Button disabled={name.trim().length < 2} onClick={() => void add()}>
          Add vendor
        </Button>
      </p>
      {vendors.length > 0 && (
        <>
          <h3>Vendors</h3>
          <ul className="plain-list">
            {vendors.map((v) => (
              <VendorRow key={v.id} vendor={v} onSaved={onSaved} />
            ))}
          </ul>
        </>
      )}
    </div>
  );
}

/** Rename a vendor, change its contact, or retire it (a retired vendor cannot be chosen for new requests). */
function VendorRow({ vendor, onSaved }: { vendor: Vendor; onSaved: () => void }) {
  const session = useApiSession();
  const [editing, setEditing] = useState(false);
  const [name, setName] = useState(vendor.name);
  const [contact, setContact] = useState(vendor.contact ?? '');
  const [error, setError] = useState<string | null>(null);
  async function change(body: Record<string, unknown>) {
    setError(null);
    try {
      await apiRequest(session, `/api/v1/vendors/${vendor.id}`, { method: 'PATCH', body });
      setEditing(false);
      onSaved();
    } catch (e) {
      setError(message(e));
    }
  }
  return (
    <li>
      {editing ? (
        <div className="form form--inline">
          <Field label={`Name of ${vendor.name}`}>
            {(p) => <input {...p} value={name} onChange={(e) => setName(e.target.value)} />}
          </Field>
          <Field label={`Contact of ${vendor.name}`}>
            {(p) => <input {...p} value={contact} onChange={(e) => setContact(e.target.value)} />}
          </Field>
          <Button
            variant="primary"
            disabled={name.trim().length < 2}
            onClick={() => void change({ name: name.trim(), contact: contact.trim() })}
          >
            {`Save ${vendor.name}`}
          </Button>
          <Button variant="quiet" onClick={() => setEditing(false)}>
            Cancel
          </Button>
        </div>
      ) : (
        <>
          <strong>{vendor.name}</strong>
          {vendor.contact ? `, ${vendor.contact}` : ''}{' '}
          <Button variant="quiet" aria-label={`Edit ${vendor.name}`} onClick={() => setEditing(true)}>
            Edit
          </Button>
          <Button
            variant="quiet"
            aria-label={`Retire ${vendor.name}`}
            onClick={() => void change({ active: false })}
          >
            Retire
          </Button>
        </>
      )}
      {error && (
        <p className="notice" role="alert">
          {error}
        </p>
      )}
    </li>
  );
}

function Raise({
  yearId,
  budgets,
  vendors,
  chains,
  onSaved,
}: {
  yearId: string;
  budgets: Budget[];
  vendors: Vendor[];
  chains: WorkflowChain[];
  onSaved: () => void;
}) {
  const session = useApiSession();
  const [budgetId, setBudgetId] = useState('');
  const [vendorId, setVendorId] = useState('');
  const [chainId, setChainId] = useState('');
  const [title, setTitle] = useState('');
  const [amount, setAmount] = useState('');
  const [description, setDescription] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const paise = rupeesToPaise(amount);
  async function send() {
    setBusy(true);
    setError(null);
    try {
      await apiRequest(session, `/api/v1/academic-years/${yearId}/purchase-requests`, {
        method: 'POST',
        body: {
          budgetId,
          vendorId: vendorId || undefined,
          title: title.trim(),
          description: description.trim() || undefined,
          amountPaise: paise,
          chainId: chainId || undefined,
        },
      });
      setTitle('');
      setAmount('');
      setDescription('');
      onSaved();
    } catch (e) {
      setError(message(e));
    } finally {
      setBusy(false);
    }
  }
  return (
    <section aria-labelledby="raise-h">
      <h2 id="raise-h">Raise a purchase request</h2>
      <div className="form form--inline">
        <Field label="Budget">
          {(p) => (
            <select {...p} value={budgetId} onChange={(e) => setBudgetId(e.target.value)}>
              <option value="">Choose a budget</option>
              {budgets.map((b) => (
                <option key={b.id} value={b.id}>
                  {b.category}
                </option>
              ))}
            </select>
          )}
        </Field>
        <Field label="Vendor" hint="Optional">
          {(p) => (
            <select {...p} value={vendorId} onChange={(e) => setVendorId(e.target.value)}>
              <option value="">No vendor yet</option>
              {vendors.map((v) => (
                <option key={v.id} value={v.id}>
                  {v.name}
                </option>
              ))}
            </select>
          )}
        </Field>
        {chains.length > 0 && (
          <Field
            label="Approval chain"
            hint="Optional. Without one, the principal or office approves directly"
          >
            {(p) => (
              <select {...p} value={chainId} onChange={(e) => setChainId(e.target.value)}>
                <option value="">Approve directly</option>
                {chains.map((c) => (
                  <option key={c.id} value={c.id}>
                    {c.name} ({c.steps.map((st) => st.label).join(', then ')})
                  </option>
                ))}
              </select>
            )}
          </Field>
        )}
        <Field label="What is needed">
          {(p) => <input {...p} value={title} maxLength={200} onChange={(e) => setTitle(e.target.value)} />}
        </Field>
        <Field label="Amount (₹)" hint="Above ₹50,000 the principal must approve">
          {(p) => (
            <input {...p} inputMode="decimal" value={amount} onChange={(e) => setAmount(e.target.value)} />
          )}
        </Field>
        <Field label="Why" hint="Optional">
          {(p) => (
            <textarea {...p} rows={2} value={description} onChange={(e) => setDescription(e.target.value)} />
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
          disabled={!budgetId || title.trim().length < 3 || paise === null}
          onClick={() => void send()}
        >
          Send request
        </Button>
      </p>
    </section>
  );
}

function RequestRow({
  me,
  r,
  vendors,
  onChanged,
}: {
  me: Me;
  r: PurchaseRequest;
  vendors: Vendor[];
  onChanged: () => void;
}) {
  const session = useApiSession();
  const [note, setNote] = useState('');
  const [reference, setReference] = useState('');
  const left = r.amountPaise - (r.paidPaise ?? 0);
  const [payRupees, setPayRupees] = useState('');
  const [goodsRupees, setGoodsRupees] = useState('');
  const [goodsNote, setGoodsNote] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const mine = r.requestedBy === me.displayName;
  const payPaise = payRupees.trim() === '' ? left : rupeesToPaise(payRupees);
  const goodsPaise = rupeesToPaise(goodsRupees);

  async function call(path: string, body: unknown) {
    setBusy(true);
    setError(null);
    try {
      await apiRequest(session, `/api/v1/purchase-requests/${r.id}/${path}`, { method: 'POST', body });
      setNote('');
      setReference('');
      setPayRupees('');
      setGoodsRupees('');
      setGoodsNote('');
      onChanged();
    } catch (e) {
      setError(message(e));
    } finally {
      setBusy(false);
    }
  }

  const tone = r.status === 'SUBMITTED' ? 'warning' : r.status === 'REJECTED' ? 'danger' : 'info';
  return (
    <li>
      <p>
        <strong>{r.title}</strong> {formatPaise(r.amountPaise)}{' '}
        <span className="muted">
          {r.category}
          {r.vendor ? `, ${r.vendor}` : ''}, by {r.requestedBy}
        </span>{' '}
        <StatusBadge tone={tone}>{STATUS[r.status]}</StatusBadge>
        {r.needsPrincipal && r.status === 'SUBMITTED' && <> (needs the principal)</>}
      </p>
      {r.paymentReference && (
        <p className="muted">
          Paid {formatPaise(r.paidPaise ?? 0)} of {formatPaise(r.amountPaise)}, last ref {r.paymentReference}
        </p>
      )}
      {(r.status === 'APPROVED' || r.status === 'PAID') && (
        <p className="muted">{`Goods received: ${formatPaise(r.receivedPaise ?? 0)} of ${formatPaise(r.amountPaise)}`}</p>
      )}
      {error && (
        <p className="notice" role="alert">
          {error}
        </p>
      )}
      <AttachedFiles
        path={`/api/v1/purchase-requests/${r.id}/files`}
        what={r.title}
        canAdd={r.status === 'SUBMITTED' || r.status === 'APPROVED'}
      />
      <PurchaseQuotes
        requestId={r.id}
        title={r.title}
        status={r.status}
        vendors={vendors}
        canChoose={canApprove(me) && !mine}
        canAdd={mine || canApprove(me) || canRaise(me)}
      />
      {r.status === 'SUBMITTED' && (
        <div>
          {r.workflowRequestId && (
            <p className="muted">
              In the approval chain{r.waitingFor ? `, waiting for ${r.waitingFor}` : ''}. Decide it on the
              Approvals page.
            </p>
          )}
          {canApprove(me) && !mine && !r.workflowRequestId && (
            <>
              <Field label={`Note for ${r.title}`} hint="Required to reject">
                {(p) => <input {...p} value={note} onChange={(e) => setNote(e.target.value)} />}
              </Field>
              <p className="form__actions">
                <Button busy={busy} onClick={() => void call('decision', { decision: 'APPROVE', note })}>
                  {`Approve ${r.title}`}
                </Button>{' '}
                <Button
                  variant="quiet"
                  busy={busy}
                  disabled={note.trim().length < 5}
                  onClick={() => void call('decision', { decision: 'REJECT', note })}
                >
                  {`Reject ${r.title}`}
                </Button>
              </p>
            </>
          )}
          {mine && (
            <Button variant="quiet" busy={busy} onClick={() => void call('decision', { decision: 'CANCEL' })}>
              {`Withdraw ${r.title}`}
            </Button>
          )}
        </div>
      )}
      {r.status === 'APPROVED' && canPay(me) && (
        <div>
          <Field label={`Payment reference for ${r.title}`} hint="Bank or cheque reference">
            {(p) => <input {...p} value={reference} onChange={(e) => setReference(e.target.value)} />}
          </Field>
          <Field
            label={`Amount for ${r.title}`}
            hint={`In rupees. Leave empty to pay what is left (${formatPaise(left)}); a smaller amount is a part payment.`}
          >
            {(p) => (
              <input
                {...p}
                inputMode="decimal"
                value={payRupees}
                onChange={(e) => setPayRupees(e.target.value)}
              />
            )}
          </Field>
          <p className="form__actions">
            <Button
              busy={busy}
              disabled={reference.trim().length < 2 || payPaise === null || payPaise < 1}
              onClick={() =>
                void call('payment', {
                  amountPaise: payPaise,
                  paidOn: new Date().toISOString().slice(0, 10),
                  reference,
                })
              }
            >
              {`Record payment for ${r.title}`}
            </Button>
          </p>
        </div>
      )}
      {(r.status === 'APPROVED' || r.status === 'PAID') &&
        (mine || canPay(me)) &&
        (r.receivedPaise ?? 0) < r.amountPaise && (
          <div>
            <Field label={`Value of goods received for ${r.title}`} hint="In rupees">
              {(p) => (
                <input
                  {...p}
                  inputMode="decimal"
                  value={goodsRupees}
                  onChange={(e) => setGoodsRupees(e.target.value)}
                />
              )}
            </Field>
            <Field label={`What arrived for ${r.title}`}>
              {(p) => <input {...p} value={goodsNote} onChange={(e) => setGoodsNote(e.target.value)} />}
            </Field>
            <p className="form__actions">
              <Button
                busy={busy}
                disabled={goodsPaise === null || goodsPaise < 1 || goodsNote.trim().length < 3}
                onClick={() =>
                  void call('receipts', {
                    valuePaise: goodsPaise,
                    receivedOn: new Date().toLocaleDateString('en-CA', { timeZone: 'Asia/Kolkata' }),
                    note: goodsNote.trim(),
                  })
                }
              >
                {`Record goods received for ${r.title}`}
              </Button>
            </p>
          </div>
        )}
    </li>
  );
}

function BudgetCarryOver({
  yearId,
  others,
  onDone,
}: {
  yearId: string;
  others: AcademicYear[];
  onDone: () => void;
}) {
  const session = useApiSession();
  const [from, setFrom] = useState('');
  const [mode, setMode] = useState<'SAME' | 'UNSPENT'>('SAME');
  const [error, setError] = useState<string | null>(null);
  if (others.length === 0) return null;
  const chosen = from || others[0]!.id;
  async function run() {
    setError(null);
    try {
      await apiRequest(session, `/api/v1/academic-years/${yearId}/budgets/carry-over`, {
        method: 'POST',
        body: { fromYearId: chosen, mode },
      });
      onDone();
    } catch (e) {
      setError(e instanceof ApiError ? e.detail : 'Something went wrong. Try again.');
    }
  }
  return (
    <div className="form form--inline" role="group" aria-label="Start from an earlier year">
      <Field label="Carry budgets from">
        {(p) => (
          <select {...p} value={chosen} onChange={(e) => setFrom(e.target.value)}>
            {others.map((y) => (
              <option key={y.id} value={y.id}>
                {y.label}
              </option>
            ))}
          </select>
        )}
      </Field>
      <Field label="Carry">
        {(p) => (
          <select {...p} value={mode} onChange={(e) => setMode(e.target.value as 'SAME' | 'UNSPENT')}>
            <option value="SAME">The same amounts</option>
            <option value="UNSPENT">Only what was left</option>
          </select>
        )}
      </Field>
      <Button variant="quiet" onClick={() => void run()}>
        Carry budgets
      </Button>
      {error && <p role="alert">{error}</p>}
    </div>
  );
}
