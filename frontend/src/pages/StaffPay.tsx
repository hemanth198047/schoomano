import { useState } from 'react';
import { ApiError, apiRequest } from '../api/client';
import type { Payslip, StaffMember } from '../api/types';
import { useApiSession } from '../app/session';
import { useApiResource } from '../app/useApiResource';
import { Button } from '../components/Button';
import { Field } from '../components/Field';
import { formatDay, formatPaise } from '../lib/format';

const message = (e: unknown) => (e instanceof ApiError ? e.detail : 'Something went wrong. Try again.');

/** B172: a member of staff's own paid months, each printable as a payslip. */
export function MyPayslips() {
  const [slips] = useApiResource<Payslip[]>('/api/v1/me/payslips');
  const [open, setOpen] = useState<string | null>(null);
  if (slips.status !== 'ready' || !Array.isArray(slips.data) || slips.data.length === 0) return null;
  return (
    <section aria-labelledby="slips-h">
      <h2 id="slips-h">Your payslips</h2>
      <ul className="plain-list">
        {slips.data.map((s) => (
          <li key={s.id}>
            {s.month}: {formatPaise(s.netPaise)}{' '}
            <Button
              variant="quiet"
              onClick={() => setOpen(open === s.id ? null : s.id)}
              aria-expanded={open === s.id}
            >
              {`Payslip for ${s.month}`}
            </Button>
            {open === s.id && <Slip s={s} />}
          </li>
        ))}
      </ul>
    </section>
  );
}

function Slip({ s }: { s: Payslip }) {
  return (
    <div className="payslip">
      <h3>Payslip, {s.month}</h3>
      <p>
        {s.name}, {s.employeeNo}, {s.designation}. {s.campus}.
      </p>
      <table>
        <caption>Pay for {s.month}</caption>
        <tbody>
          <tr>
            <th scope="row">Basic</th>
            <td>{formatPaise(s.basicPaise)}</td>
          </tr>
          <tr>
            <th scope="row">Allowances</th>
            <td>{formatPaise(s.allowancesPaise)}</td>
          </tr>
          <tr>
            <th scope="row">Deductions</th>
            <td>{formatPaise(s.deductionsPaise)}</td>
          </tr>
          <tr>
            <th scope="row">Net pay</th>
            <td>
              <strong>{formatPaise(s.netPaise)}</strong>
            </td>
          </tr>
        </tbody>
      </table>
      <p className="muted">
        Paid {s.paidOn ? formatDay(s.paidOn) : ''}. {s.note ?? ''}
      </p>
      <p className="no-print">
        <Button variant="quiet" onClick={() => window.print()}>
          Print this payslip
        </Button>
      </p>
    </div>
  );
}

const KINDS = { FULL_TIME: 'Full time', PART_TIME: 'Part time', CONTRACT: 'Contract' } as const;

/** B172: HR corrects a staff record, also for someone who has left. The reason is kept in the audit trail. */
export function ProfileCorrection({
  campusId,
  staff,
  onSaved,
}: {
  campusId: string;
  staff: StaffMember[];
  onSaved: () => void;
}) {
  const session = useApiSession();
  const [who, setWho] = useState('');
  const person = staff.find((s) => s.personId === (who || staff[0]?.personId));
  const [designation, setDesignation] = useState<string | null>(null);
  const [department, setDepartment] = useState<string | null>(null);
  const [kind, setKind] = useState<keyof typeof KINDS | null>(null);
  const [reason, setReason] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [done, setDone] = useState(false);
  if (staff.length === 0 || !person) return null;
  const d = designation ?? person.designation;
  const dept = department ?? person.department ?? '';
  const k = kind ?? person.employmentType;
  async function save() {
    setError(null);
    setDone(false);
    try {
      await apiRequest(session, `/api/v1/campuses/${campusId}/staff/${person?.personId}/profile`, {
        method: 'PUT',
        body: {
          designation: d.trim(),
          department: dept.trim() || undefined,
          employmentType: k,
          reason: reason.trim(),
        },
      });
      setReason('');
      setDone(true);
      onSaved();
    } catch (e) {
      setError(message(e));
    }
  }
  return (
    <section aria-labelledby="correct-h">
      <h2 id="correct-h">Correct a staff record</h2>
      <p className="muted">Works for people who have left too. Say why; it is kept.</p>
      <div className="form">
        <Field label="Person">
          {(p) => (
            <select
              {...p}
              value={person.personId}
              onChange={(e) => {
                setWho(e.target.value);
                setDesignation(null);
                setDepartment(null);
                setKind(null);
              }}
            >
              {staff.map((s) => (
                <option key={s.personId} value={s.personId}>
                  {s.name}
                  {s.status === 'LEFT' ? ' (left)' : ''}
                </option>
              ))}
            </select>
          )}
        </Field>
        <Field label="Designation">
          {(p) => <input {...p} value={d} maxLength={80} onChange={(e) => setDesignation(e.target.value)} />}
        </Field>
        <Field label="Department">
          {(p) => (
            <input {...p} value={dept} maxLength={80} onChange={(e) => setDepartment(e.target.value)} />
          )}
        </Field>
        <Field label="Employment">
          {(p) => (
            <select {...p} value={k} onChange={(e) => setKind(e.target.value as keyof typeof KINDS)}>
              {Object.entries(KINDS).map(([v, label]) => (
                <option key={v} value={v}>
                  {label}
                </option>
              ))}
            </select>
          )}
        </Field>
        <Field label="Reason for the correction">
          {(p) => <input {...p} value={reason} maxLength={200} onChange={(e) => setReason(e.target.value)} />}
        </Field>
        <Button
          variant="primary"
          disabled={reason.trim().length < 3 || d.trim().length < 2}
          onClick={() => void save()}
        >
          Save correction
        </Button>
        {done && <p role="status">Saved.</p>}
        {error && <p role="alert">{error}</p>}
      </div>
    </section>
  );
}
