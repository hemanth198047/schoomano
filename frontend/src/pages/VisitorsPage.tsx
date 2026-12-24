import { useState } from 'react';
import { ApiError, apiRequest } from '../api/client';
import type {
  AcademicStructure,
  AuthorisedCollector,
  Campus,
  ExpectedVisit,
  GatePass,
  IdKind,
  Me,
  StudentListItem,
  Visit,
  VisitHost,
} from '../api/types';
import { useApiSession } from '../app/session';
import { useApiResource } from '../app/useApiResource';
import { Button } from '../components/Button';
import { Field } from '../components/Field';
import { PageHeader } from '../components/PageHeader';
import { EmptyState, ErrorState, LoadingState } from '../components/States';
import { StatusBadge } from '../components/StatusBadge';
import { formatDateTime, formatDay } from '../lib/format';
import { StandingPasses } from './StandingPasses';
import { VisitorGroup } from './VisitorGroup';

const has = (me: Me, ...keys: string[]) => me.roles.some((r) => keys.includes(r.roleKey));
export const canRecordVisitors = (me: Me) => has(me, 'campus_admin', 'group_admin', 'front_desk');
export const canExpectVisitors = (me: Me) =>
  has(me, 'campus_admin', 'group_admin', 'principal', 'teacher', 'finance_officer');
export const canSeeVisitorLog = (me: Me) => canRecordVisitors(me) || has(me, 'principal');
export const canSeeVisitors = (me: Me) => canSeeVisitorLog(me) || canExpectVisitors(me);

const message = (e: unknown) => (e instanceof ApiError ? e.detail : 'Something went wrong. Try again.');

export function VisitorsPage({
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
  return (
    <>
      <PageHeader title="Visitors" lead="Who is on campus, who they came to see, and when they left." />
      {!canSeeVisitors(me) ? (
        <EmptyState title="Not available">
          <p>Visitors are handled by school staff.</p>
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
          {campusId === null ? (
            <EmptyState title="No campus yet" />
          ) : (
            <Body key={campusId} me={me} campusId={campusId} />
          )}
        </>
      )}
    </>
  );
}

function Body({ me, campusId }: { me: Me; campusId: string }) {
  const [today, setToday] = useState(false);
  const [visits, reload] = useApiResource<Visit[]>(
    canSeeVisitorLog(me) ? `/api/v1/campuses/${campusId}/visits?view=${today ? 'today' : 'inside'}` : null,
  );
  const [gate, reloadGate] = useApiResource<ExpectedVisit[]>(
    canRecordVisitors(me) ? `/api/v1/campuses/${campusId}/expected-visitors?view=today` : null,
  );
  const [mine, reloadMine] = useApiResource<ExpectedVisit[]>(
    canExpectVisitors(me) ? `/api/v1/campuses/${campusId}/expected-visitors?view=mine` : null,
  );
  const refresh = () => {
    reload();
    reloadGate();
    reloadMine();
  };
  return (
    <>
      {canSeeVisitorLog(me) && (
        <section aria-labelledby="log-h">
          <h2 id="log-h">{today ? 'Today’s visitors' : 'Inside now'}</h2>
          <p>
            <Button variant="quiet" onClick={() => setToday(!today)}>
              {today ? 'Show who is inside now' : 'Show everyone today'}
            </Button>
          </p>
          {visits.status === 'loading' && <LoadingState label="Loading visitors" />}
          {visits.status === 'error' && <ErrorState error={visits.error} onRetry={reload} />}
          {visits.status === 'ready' &&
            (visits.data.length === 0 ? (
              <EmptyState title={today ? 'No visitors today' : 'Nobody is inside'} />
            ) : (
              <ul className="plain-list">
                {visits.data.map((v) => (
                  <VisitRow key={v.id} v={v} canRecord={canRecordVisitors(me)} onChanged={refresh} />
                ))}
              </ul>
            ))}
        </section>
      )}
      {canRecordVisitors(me) && (
        <section aria-labelledby="gate-h">
          <h2 id="gate-h">Expected today</h2>
          {gate.status === 'ready' &&
            (gate.data.length === 0 ? (
              <p className="muted">Nobody has been announced for today.</p>
            ) : (
              <ul className="plain-list">
                {gate.data.map((e) => (
                  <ArrivalRow key={e.id} e={e} onChanged={refresh} />
                ))}
              </ul>
            ))}
        </section>
      )}
      {canRecordVisitors(me) && <CheckIn campusId={campusId} onSaved={refresh} />}
      {canRecordVisitors(me) && <VisitorGroup campusId={campusId} onChanged={refresh} />}
      <StandingPasses
        campusId={campusId}
        canRecord={canRecordVisitors(me)}
        canVouch={canExpectVisitors(me)}
        onChanged={refresh}
      />
      {canSeeVisitors(me) && <GatePasses me={me} campusId={campusId} />}
      {canExpectVisitors(me) && (
        <Announce campusId={campusId} mine={mine.status === 'ready' ? mine.data : []} onChanged={refresh} />
      )}
    </>
  );
}

function ArrivalRow({ e, onChanged }: { e: ExpectedVisit; onChanged: () => void }) {
  const session = useApiSession();
  const [badge, setBadge] = useState('');
  const [error, setError] = useState<string | null>(null);
  async function arrive() {
    setError(null);
    try {
      await apiRequest(session, `/api/v1/expected-visitors/${e.id}/arrive`, {
        method: 'POST',
        body: { badgeNo: badge.trim() || undefined },
      });
      setBadge('');
      onChanged();
    } catch (err) {
      setError(message(err));
    }
  }
  return (
    <li>
      <p>
        <strong>{e.visitorName}</strong>{' '}
        <span className="muted">
          {e.purpose}, to see {e.host}
          {e.organisation ? `, ${e.organisation}` : ''}
        </span>
      </p>
      <div className="form form--inline">
        <Field label={`Badge for ${e.visitorName}`} hint="Optional">
          {(p) => <input {...p} value={badge} onChange={(ev) => setBadge(ev.target.value)} />}
        </Field>
        <Button onClick={() => void arrive()}>{`Check in ${e.visitorName}`}</Button>
      </div>
      {error && <p role="alert">{error}</p>}
    </li>
  );
}

function Announce({
  campusId,
  mine,
  onChanged,
}: {
  campusId: string;
  mine: ExpectedVisit[];
  onChanged: () => void;
}) {
  const session = useApiSession();
  const [name, setName] = useState('');
  const [organisation, setOrganisation] = useState('');
  const [purpose, setPurpose] = useState('');
  const [on, setOn] = useState('');
  const [error, setError] = useState<string | null>(null);
  async function save() {
    setError(null);
    try {
      await apiRequest(session, `/api/v1/campuses/${campusId}/expected-visitors`, {
        method: 'POST',
        body: {
          visitorName: name.trim(),
          organisation: organisation.trim() || undefined,
          purpose: purpose.trim(),
          expectedOn: on,
        },
      });
      setName('');
      setOrganisation('');
      setPurpose('');
      setOn('');
      onChanged();
    } catch (e) {
      setError(message(e));
    }
  }
  async function cancel(e: ExpectedVisit) {
    setError(null);
    try {
      await apiRequest(session, `/api/v1/expected-visitors/${e.id}/cancel`, { method: 'POST' });
      onChanged();
    } catch (err) {
      setError(message(err));
    }
  }
  return (
    <section aria-labelledby="ann-h">
      <h2 id="ann-h">Announce a guest</h2>
      {mine.length > 0 && (
        <ul className="plain-list" aria-label="Your announced guests">
          {mine.map((e) => (
            <li key={e.id}>
              {e.visitorName}, {formatDay(e.expectedOn)} <span className="muted">{e.purpose}</span>{' '}
              <Button variant="quiet" onClick={() => void cancel(e)}>{`Cancel ${e.visitorName}`}</Button>
            </li>
          ))}
        </ul>
      )}
      <div className="form">
        <Field label="Guest name">
          {(p) => <input {...p} value={name} onChange={(e) => setName(e.target.value)} />}
        </Field>
        <Field label="Guest organisation" hint="Optional">
          {(p) => <input {...p} value={organisation} onChange={(e) => setOrganisation(e.target.value)} />}
        </Field>
        <Field label="Why they are coming">
          {(p) => <input {...p} value={purpose} onChange={(e) => setPurpose(e.target.value)} />}
        </Field>
        <Field label="Expected on">
          {(p) => <input {...p} type="date" value={on} onChange={(e) => setOn(e.target.value)} />}
        </Field>
        {error && <p role="alert">{error}</p>}
        <Button
          onClick={() => void save()}
          disabled={name.trim().length < 2 || purpose.trim().length < 2 || !on}
        >
          Announce guest
        </Button>
      </div>
    </section>
  );
}

function VisitRow({ v, canRecord, onChanged }: { v: Visit; canRecord: boolean; onChanged: () => void }) {
  const session = useApiSession();
  const [error, setError] = useState<string | null>(null);
  async function out() {
    setError(null);
    try {
      await apiRequest(session, `/api/v1/visits/${v.id}/checkout`, { method: 'POST' });
      onChanged();
    } catch (e) {
      setError(message(e));
    }
  }
  return (
    <li>
      <p>
        <strong>{v.visitorName}</strong>{' '}
        <StatusBadge tone={v.inside ? 'warning' : 'neutral'}>{v.inside ? 'Inside' : 'Left'}</StatusBadge>{' '}
        <span className="muted">
          {v.purpose}
          {v.host ? `, to see ${v.host}` : ''}
          {v.organisation ? `, ${v.organisation}` : ''}
          {v.badgeNo ? `, badge ${v.badgeNo}` : ''}
          {v.idChecked ? `, ID seen: ${ID_LABEL[v.idChecked]}` : ''}, in {formatDateTime(v.checkedInAt)}
          {v.checkedOutAt ? `, out ${formatDateTime(v.checkedOutAt)}` : ''}
        </span>
        {v.inside && canRecord && (
          <>
            {' '}
            <Button variant="quiet" onClick={() => void out()}>{`Check out ${v.visitorName}`}</Button>
          </>
        )}
      </p>
      {error && <p role="alert">{error}</p>}
    </li>
  );
}

const ID_LABEL: Record<IdKind, string> = {
  AADHAAR: 'Aadhaar',
  PASSPORT: 'Passport',
  DRIVING_LICENCE: 'Driving licence',
  VOTER_ID: 'Voter ID',
  PAN: 'PAN card',
  EMPLOYEE_ID: 'Employee ID',
  OTHER: 'Other photo ID',
};

function CheckIn({ campusId, onSaved }: { campusId: string; onSaved: () => void }) {
  const session = useApiSession();
  const [staff] = useApiResource<VisitHost[]>(`/api/v1/campuses/${campusId}/visit-hosts`);
  const [name, setName] = useState('');
  const [organisation, setOrganisation] = useState('');
  const [phone, setPhone] = useState('');
  const [purpose, setPurpose] = useState('');
  const [host, setHost] = useState('');
  const [badge, setBadge] = useState('');
  const [idChecked, setIdChecked] = useState('');
  const [error, setError] = useState<string | null>(null);
  async function save() {
    setError(null);
    try {
      await apiRequest(session, `/api/v1/campuses/${campusId}/visits`, {
        method: 'POST',
        body: {
          visitorName: name.trim(),
          organisation: organisation.trim() || undefined,
          phone: phone.trim() || undefined,
          purpose: purpose.trim(),
          hostPersonId: host || undefined,
          badgeNo: badge.trim() || undefined,
          idChecked: idChecked || undefined,
        },
      });
      setIdChecked('');
      setName('');
      setOrganisation('');
      setPhone('');
      setPurpose('');
      setHost('');
      setBadge('');
      onSaved();
    } catch (e) {
      setError(message(e));
    }
  }
  return (
    <section aria-labelledby="in-h">
      <h2 id="in-h">Check a visitor in</h2>
      <div className="form">
        <Field label="Visitor name">
          {(p) => <input {...p} value={name} onChange={(e) => setName(e.target.value)} />}
        </Field>
        <Field label="Organisation" hint="Optional">
          {(p) => <input {...p} value={organisation} onChange={(e) => setOrganisation(e.target.value)} />}
        </Field>
        <Field label="Phone" hint="Optional">
          {(p) => <input {...p} inputMode="tel" value={phone} onChange={(e) => setPhone(e.target.value)} />}
        </Field>
        <Field label="Purpose of visit">
          {(p) => <input {...p} value={purpose} onChange={(e) => setPurpose(e.target.value)} />}
        </Field>
        <Field label="Here to see" hint="Optional">
          {(p) => (
            <select {...p} value={host} onChange={(e) => setHost(e.target.value)}>
              <option value="">Nobody in particular</option>
              {staff.status === 'ready' &&
                staff.data.map((s) => (
                  <option key={s.personId} value={s.personId}>
                    {s.name}
                  </option>
                ))}
            </select>
          )}
        </Field>
        <Field label="Badge number" hint="Optional">
          {(p) => <input {...p} value={badge} onChange={(e) => setBadge(e.target.value)} />}
        </Field>
        <Field label="Photo ID seen" hint="Optional. Only the kind is kept, never the number">
          {(p) => (
            <select {...p} value={idChecked} onChange={(e) => setIdChecked(e.target.value)}>
              <option value="">Not checked</option>
              {(Object.keys(ID_LABEL) as IdKind[]).map((k) => (
                <option key={k} value={k}>
                  {ID_LABEL[k]}
                </option>
              ))}
            </select>
          )}
        </Field>
        {error && <p role="alert">{error}</p>}
        <Button onClick={() => void save()} disabled={name.trim().length < 2 || purpose.trim().length < 2}>
          Check in
        </Button>
      </div>
    </section>
  );
}

function GatePasses({ me, campusId }: { me: Me; campusId: string }) {
  const session = useApiSession();
  const [passes, reload] = useApiResource<GatePass[]>(
    canSeeVisitorLog(me) ? `/api/v1/campuses/${campusId}/gate-passes` : null,
  );
  const [structure] = useApiResource<AcademicStructure>(
    canExpectVisitors(me) ? `/api/v1/campuses/${campusId}/academic-structure` : null,
  );
  const yearId = structure.status === 'ready' ? structure.data.year?.id : undefined;
  const [query, setQuery] = useState('');
  const [submitted, setSubmitted] = useState('');
  const [found] = useApiResource<{ students: StudentListItem[] }>(
    yearId && submitted
      ? `/api/v1/academic-years/${yearId}/students?limit=8&q=${encodeURIComponent(submitted)}`
      : null,
  );
  const [student, setStudent] = useState<StudentListItem | null>(null);
  const [reason, setReason] = useState('');
  const [name, setName] = useState('');
  const [relation, setRelation] = useState('');
  const [phone, setPhone] = useState('');
  const [error, setError] = useState<string | null>(null);

  async function act(path: string, body: unknown) {
    setError(null);
    try {
      await apiRequest(session, path, { method: 'POST', body });
      reload();
      return true;
    } catch (e) {
      setError(e instanceof ApiError ? e.detail : 'Something went wrong. Try again.');
      return false;
    }
  }

  async function issue() {
    if (!student) return;
    const ok = await act(`/api/v1/campuses/${campusId}/gate-passes`, {
      studentId: student.id,
      reason: reason.trim(),
      collectorName: name.trim(),
      collectorRelation: relation.trim(),
      collectorPhone: phone.trim() || null,
    });
    if (ok) {
      setStudent(null);
      setReason('');
      setName('');
      setRelation('');
      setPhone('');
      setQuery('');
      setSubmitted('');
    }
  }

  return (
    <section aria-labelledby="pass-h">
      <h2 id="pass-h">Gate passes today</h2>
      {error && (
        <p className="notice" role="alert">
          {error}
        </p>
      )}
      {passes.status === 'ready' &&
        (passes.data.length === 0 ? (
          <p className="muted">No passes for today.</p>
        ) : (
          <ul className="plain-list">
            {passes.data.map((p) => (
              <li key={p.id}>
                {p.student} leaves with {p.collectorName} ({p.collectorRelation}): {p.reason}.{' '}
                {p.status === 'RELEASED' ? (
                  <span>Left at {p.releasedAt ? formatDateTime(p.releasedAt) : ''}</span>
                ) : p.status === 'CANCELLED' ? (
                  <span className="muted">Cancelled</span>
                ) : (
                  <>
                    {canRecordVisitors(me) && (
                      <Button
                        variant="quiet"
                        onClick={() => void act(`/api/v1/gate-passes/${p.id}/release`, {})}
                      >
                        {`Let ${p.student} go`}
                      </Button>
                    )}
                    {canExpectVisitors(me) && (
                      <Button
                        variant="quiet"
                        onClick={() => void act(`/api/v1/gate-passes/${p.id}/cancel`, {})}
                      >
                        {`Cancel pass for ${p.student}`}
                      </Button>
                    )}
                  </>
                )}
              </li>
            ))}
          </ul>
        ))}
      {canExpectVisitors(me) && (
        <form
          className="form"
          aria-label="Issue a gate pass"
          onSubmit={(e) => {
            e.preventDefault();
            void issue();
          }}
        >
          {student ? (
            <p>
              Pass for {student.displayName}{' '}
              <Button variant="quiet" onClick={() => setStudent(null)}>
                Choose another child
              </Button>
            </p>
          ) : (
            <>
              <div className="form form--inline">
                <Field label="Find the child">
                  {(p) => <input {...p} value={query} onChange={(e) => setQuery(e.target.value)} />}
                </Field>
                <Button disabled={query.trim().length < 2} onClick={() => setSubmitted(query.trim())}>
                  Search children
                </Button>
              </div>
              {found.status === 'ready' && (
                <ul className="plain-list">
                  {found.data.students.map((s) => (
                    <li key={s.id}>
                      {s.displayName}{' '}
                      <Button variant="quiet" onClick={() => setStudent(s)}>
                        {`Choose ${s.displayName}`}
                      </Button>
                    </li>
                  ))}
                </ul>
              )}
            </>
          )}
          {student && (
            <Collectors
              key={student.id}
              studentId={student.id}
              entered={{ name: name.trim(), relation: relation.trim(), phone: phone.trim() }}
              onUse={(c) => {
                setName(c.name);
                setRelation(c.relation);
                setPhone(c.phone ?? '');
              }}
            />
          )}
          <Field label="Reason for leaving" required>
            {(p) => (
              <input {...p} value={reason} maxLength={200} onChange={(e) => setReason(e.target.value)} />
            )}
          </Field>
          <Field label="Who is collecting" required>
            {(p) => <input {...p} value={name} maxLength={80} onChange={(e) => setName(e.target.value)} />}
          </Field>
          <Field label="Relation to the child" required>
            {(p) => (
              <input {...p} value={relation} maxLength={40} onChange={(e) => setRelation(e.target.value)} />
            )}
          </Field>
          <Field label="Collector's phone">
            {(p) => <input {...p} value={phone} maxLength={20} onChange={(e) => setPhone(e.target.value)} />}
          </Field>
          <Button
            type="submit"
            variant="primary"
            disabled={
              !student || reason.trim().length < 3 || name.trim().length < 2 || relation.trim().length < 2
            }
          >
            Issue pass
          </Button>
        </form>
      )}
    </section>
  );
}

function Collectors({
  studentId,
  entered,
  onUse,
}: {
  studentId: string;
  entered: { name: string; relation: string; phone: string };
  onUse: (c: AuthorisedCollector) => void;
}) {
  const session = useApiSession();
  const [list, reload] = useApiResource<AuthorisedCollector[]>(`/api/v1/students/${studentId}/collectors`);
  const [error, setError] = useState<string | null>(null);
  const call = async (path: string, body?: unknown) => {
    setError(null);
    try {
      await apiRequest(session, path, { method: 'POST', body });
      reload();
    } catch (e) {
      setError(e instanceof ApiError ? e.detail : 'Something went wrong. Try again.');
    }
  };
  const known = list.status === 'ready' ? list.data : [];
  const canAdd =
    entered.name.length >= 2 &&
    entered.relation.length >= 2 &&
    !known.some((c) => c.name.toLowerCase() === entered.name.toLowerCase());
  return (
    <div>
      {known.length > 0 && (
        <ul className="plain-list" aria-label="Adults the family has named">
          {known.map((c) => (
            <li key={c.id}>
              {c.name} <span className="muted">({c.relation})</span>{' '}
              <Button type="button" variant="quiet" onClick={() => onUse(c)}>{`Use ${c.name}`}</Button>
              <Button
                type="button"
                variant="quiet"
                onClick={() => void call(`/api/v1/collectors/${c.id}/retire`)}
              >{`Remove ${c.name} from the list`}</Button>
            </li>
          ))}
        </ul>
      )}
      {canAdd && (
        <Button
          type="button"
          variant="quiet"
          onClick={() =>
            void call(`/api/v1/students/${studentId}/collectors`, {
              name: entered.name,
              relation: entered.relation,
              phone: entered.phone || undefined,
            })
          }
        >
          Save this adult on the child's list
        </Button>
      )}
      {error && <p role="alert">{error}</p>}
    </div>
  );
}
