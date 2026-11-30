import { useState } from 'react';
import { ApiError, apiRequest } from '../api/client';
import type {
  ReferralStatus,
  SupportCounsellor,
  SupportReferral,
  SupportReferralQueueItem,
} from '../api/types';
import { useApiSession } from '../app/session';
import { useApiResource } from '../app/useApiResource';
import { Button } from '../components/Button';
import { Field } from '../components/Field';
import { StatusBadge } from '../components/StatusBadge';

const message = (e: unknown) => (e instanceof ApiError ? e.detail : 'Something went wrong. Try again.');
const STATUS_LABEL: Record<ReferralStatus, string> = {
  OPEN: 'Waiting for the counsellor',
  ACCEPTED: 'Accepted',
  COMPLETED: 'Completed',
  WITHDRAWN: 'Withdrawn',
  DECLINED: 'Declined',
};

/** What is waiting for a counsellor: referrals addressed to the person signed in, oldest first. */
export function MyReferrals({
  yearId,
  onOpenCase,
}: {
  yearId: string;
  onOpenCase: (caseId: string) => void;
}) {
  const [list] = useApiResource<SupportReferralQueueItem[]>(
    `/api/v1/academic-years/${yearId}/support-referrals?mine=true&status=ACTIVE`,
  );
  if (list.status !== 'ready') return null;
  return (
    <section aria-labelledby="my-referrals-h">
      <h2 id="my-referrals-h">Referred to you</h2>
      {list.data.length === 0 ? (
        <p className="muted">Nothing is waiting for you.</p>
      ) : (
        <ul className="plain-list">
          {list.data.map((r) => (
            <li key={r.id}>
              <p>
                <strong>{r.studentName}</strong>: {r.caseTitle}{' '}
                <span className="muted">{r.at.slice(0, 10)}</span>{' '}
                <StatusBadge tone={r.status === 'OPEN' ? 'warning' : 'info'}>
                  {STATUS_LABEL[r.status]}
                </StatusBadge>{' '}
                <Button variant="quiet" onClick={() => onOpenCase(r.caseId)}>
                  {`Open ${r.studentName}'s referral`}
                </Button>
              </p>
              <p className="muted">{r.reason}</p>
            </li>
          ))}
        </ul>
      )}
    </section>
  );
}

/** Referrals on one case, and the form to add one. A referral is kept as written and ends once. */
export function Referrals({
  caseId,
  yearId,
  personId,
  referrals,
  closed,
  onChanged,
}: {
  caseId: string;
  yearId: string;
  personId: string;
  referrals: SupportReferral[];
  closed: boolean;
  onChanged: () => void;
}) {
  const session = useApiSession();
  const [counsellors] = useApiResource<SupportCounsellor[]>(`/api/v1/academic-years/${yearId}/counsellors`);
  const [kind, setKind] = useState<'COUNSELLOR' | 'EXTERNAL'>('COUNSELLOR');
  const [counsellorId, setCounsellorId] = useState('');
  const [agency, setAgency] = useState('');
  const [reason, setReason] = useState('');
  const [ending, setEnding] = useState<string | null>(null);
  const [declining, setDeclining] = useState<string | null>(null);
  const [note, setNote] = useState('');
  const [error, setError] = useState<string | null>(null);

  async function send(path: string, body: unknown, after: () => void) {
    setError(null);
    try {
      await apiRequest(session, path, { method: 'POST', body });
      after();
      onChanged();
    } catch (e) {
      setError(message(e));
    }
  }
  const people = counsellors.status === 'ready' ? counsellors.data : [];
  const ready =
    reason.trim().length >= 10 && (kind === 'COUNSELLOR' ? counsellorId !== '' : agency.trim().length >= 2);

  return (
    <>
      <h3>Referrals</h3>
      {referrals.length === 0 ? (
        <p className="muted">No referrals yet.</p>
      ) : (
        <ul className="plain-list" aria-label="Referrals">
          {referrals.map((r) => (
            <li key={r.id}>
              <p>
                {r.kind === 'COUNSELLOR' ? 'Counsellor' : 'Outside agency'}: <strong>{r.target}</strong>{' '}
                <StatusBadge
                  tone={r.status === 'OPEN' ? 'info' : r.status === 'COMPLETED' ? 'success' : 'neutral'}
                >
                  {STATUS_LABEL[r.status]}
                </StatusBadge>{' '}
                <span className="muted">
                  {r.by}, {r.at.slice(0, 10)}
                </span>
              </p>
              <p>{r.reason}</p>
              {r.outcomeNote && <p className="muted">{r.outcomeNote}</p>}
              {r.status === 'OPEN' && r.counsellorId === personId && (
                <>
                  {declining === r.id ? (
                    <>
                      <Field
                        label="Why are you declining?"
                        hint="At least 5 characters. The person who referred is told."
                      >
                        {(p) => (
                          <input
                            {...p}
                            value={note}
                            maxLength={500}
                            onChange={(e) => setNote(e.target.value)}
                          />
                        )}
                      </Field>
                      <p className="form__actions">
                        <Button
                          disabled={note.trim().length < 5}
                          onClick={() =>
                            void send(
                              `/api/v1/support-referrals/${r.id}/decline`,
                              { note: note.trim() },
                              () => {
                                setDeclining(null);
                                setNote('');
                              },
                            )
                          }
                        >
                          Confirm decline
                        </Button>{' '}
                        <Button variant="quiet" onClick={() => setDeclining(null)}>
                          Cancel
                        </Button>
                      </p>
                    </>
                  ) : (
                    <p className="form__actions">
                      <Button
                        variant="primary"
                        onClick={() =>
                          void send(`/api/v1/support-referrals/${r.id}/accept`, undefined, () => undefined)
                        }
                      >
                        Accept this referral
                      </Button>{' '}
                      <Button variant="quiet" onClick={() => setDeclining(r.id)}>
                        Decline this referral
                      </Button>
                    </p>
                  )}
                </>
              )}
              {(r.status === 'OPEN' || r.status === 'ACCEPTED') &&
                (ending === r.id ? (
                  <>
                    <Field
                      label="How did it end?"
                      hint="Required (5 characters or more) to withdraw a referral."
                    >
                      {(p) => (
                        <input
                          {...p}
                          value={note}
                          maxLength={500}
                          onChange={(e) => setNote(e.target.value)}
                        />
                      )}
                    </Field>
                    <p className="form__actions">
                      <Button
                        onClick={() =>
                          void send(
                            `/api/v1/support-referrals/${r.id}/end`,
                            { status: 'COMPLETED', note: note.trim() || undefined },
                            () => {
                              setEnding(null);
                              setNote('');
                            },
                          )
                        }
                      >
                        Mark as completed
                      </Button>{' '}
                      <Button
                        disabled={note.trim().length < 5}
                        onClick={() =>
                          void send(
                            `/api/v1/support-referrals/${r.id}/end`,
                            { status: 'WITHDRAWN', note: note.trim() },
                            () => {
                              setEnding(null);
                              setNote('');
                            },
                          )
                        }
                      >
                        Withdraw this referral
                      </Button>{' '}
                      <Button variant="quiet" onClick={() => setEnding(null)}>
                        Cancel
                      </Button>
                    </p>
                  </>
                ) : (
                  <Button
                    variant="quiet"
                    onClick={() => setEnding(r.id)}
                  >{`End referral to ${r.target}`}</Button>
                ))}
            </li>
          ))}
        </ul>
      )}
      {error && <p role="alert">{error}</p>}
      {!closed && (
        <div className="form form--inline">
          <Field label="Refer to">
            {(p) => (
              <select
                {...p}
                value={kind}
                onChange={(e) => setKind(e.target.value as 'COUNSELLOR' | 'EXTERNAL')}
              >
                <option value="COUNSELLOR">A school counsellor</option>
                <option value="EXTERNAL">An outside agency</option>
              </select>
            )}
          </Field>
          {kind === 'COUNSELLOR' ? (
            <Field label="Counsellor">
              {(p) => (
                <select {...p} value={counsellorId} onChange={(e) => setCounsellorId(e.target.value)}>
                  <option value="">Choose a counsellor</option>
                  {people.map((c) => (
                    <option key={c.id} value={c.id}>
                      {c.name}
                    </option>
                  ))}
                </select>
              )}
            </Field>
          ) : (
            <Field label="Agency" hint="2 to 120 characters">
              {(p) => (
                <input {...p} value={agency} maxLength={120} onChange={(e) => setAgency(e.target.value)} />
              )}
            </Field>
          )}
          <Field label="Why the referral" hint="10 to 1000 characters. It cannot be edited later.">
            {(p) => (
              <input {...p} value={reason} maxLength={1000} onChange={(e) => setReason(e.target.value)} />
            )}
          </Field>
          <Button
            disabled={!ready}
            onClick={() =>
              void send(
                `/api/v1/support-cases/${caseId}/referrals`,
                {
                  kind,
                  counsellorId: kind === 'COUNSELLOR' ? counsellorId : undefined,
                  agency: kind === 'EXTERNAL' ? agency.trim() : undefined,
                  reason: reason.trim(),
                },
                () => {
                  setReason('');
                  setAgency('');
                  setCounsellorId('');
                },
              )
            }
          >
            Add referral
          </Button>
        </div>
      )}
    </>
  );
}
