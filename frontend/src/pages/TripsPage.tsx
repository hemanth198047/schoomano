import { useState } from 'react';
import { ApiError, apiRequest } from '../api/client';
import type {
  AcademicStructure,
  Campus,
  Me,
  StaffMember,
  StudentListItem,
  Trip,
  TripDaySheet,
  TripParticipant,
  TripReadiness,
  WorkflowChain,
} from '../api/types';
import { useApiSession } from '../app/session';
import { useApiResource } from '../app/useApiResource';
import { Button } from '../components/Button';
import { Field } from '../components/Field';
import { PageHeader } from '../components/PageHeader';
import { EmptyState, ErrorState, LoadingState } from '../components/States';
import { formatDay, formatPaise, rupeesToPaise } from '../lib/format';
import { TripReportPanel } from './TripReportPanel';

const has = (me: Me, ...keys: string[]) => me.roles.some((r) => keys.includes(r.roleKey));
export const canManageTrips = (me: Me) => has(me, 'campus_admin', 'group_admin');
export const canCountHeads = (me: Me) => has(me, 'campus_admin', 'teacher');
export const canSeeTrips = (me: Me) => canManageTrips(me) || canCountHeads(me) || has(me, 'principal');

const message = (e: unknown) => (e instanceof ApiError ? e.detail : 'Something went wrong. Try again.');
const todayIst = () => new Date(Date.now() + 5.5 * 3600 * 1000).toISOString().slice(0, 10);
const CONSENT: Record<TripParticipant['consent'], string> = {
  NONE: 'No answer yet',
  GIVEN: 'Consent given',
  DECLINED: 'Declined',
};

export function TripsPage({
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
  const allowed = canSeeTrips(me);
  const [structure] = useApiResource<AcademicStructure>(
    allowed && campusId !== null ? `/api/v1/campuses/${campusId}/academic-structure` : null,
  );
  return (
    <>
      <PageHeader
        title="Trips"
        lead="Plan a trip, see which guardians have said yes, and count heads on the day."
      />
      {!allowed ? (
        <EmptyState title="Not available">
          <p>Trips are run by the campus office and the teachers who go on them.</p>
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
          {structure.status === 'ready' && !structure.data.year && (
            <EmptyState title="No academic year yet" />
          )}
          {structure.status === 'ready' && structure.data.year && (
            <Body
              key={structure.data.year.id}
              me={me}
              yearId={structure.data.year.id}
              campusId={campusId ?? ''}
            />
          )}
        </>
      )}
    </>
  );
}

function Body({ me, yearId, campusId }: { me: Me; yearId: string; campusId: string }) {
  const [trips, reload] = useApiResource<Trip[]>(`/api/v1/academic-years/${yearId}/trips`);
  const [openId, setOpenId] = useState<string | null>(null);
  return (
    <>
      <section aria-labelledby="trips-h">
        <h2 id="trips-h">This year</h2>
        {trips.status === 'loading' && <LoadingState label="Loading trips" />}
        {trips.status === 'error' && <ErrorState error={trips.error} onRetry={reload} />}
        {trips.status === 'ready' &&
          (trips.data.length === 0 ? (
            <EmptyState title="No trips yet" />
          ) : (
            <ul className="plain-list">
              {trips.data.map((t) => (
                <li key={t.id}>
                  <p>
                    <strong>{t.name}</strong>{' '}
                    <span className="muted">
                      {t.destination}, {formatDay(t.tripDate)}, {formatPaise(t.costPaise)}, consent by{' '}
                      {formatDay(t.consentDeadline)}, {t.invited} invited, {t.given} said yes, {t.declined}{' '}
                      said no
                      {t.status !== 'PLANNED' ? `, ${t.status.toLowerCase()}` : ''}
                      {t.approval === 'PENDING' ? ', waiting for approval' : ''}
                    </span>{' '}
                    <Button variant="quiet" onClick={() => setOpenId(openId === t.id ? null : t.id)}>
                      {openId === t.id ? `Hide ${t.name}` : `Open ${t.name}`}
                    </Button>
                  </p>
                  {openId === t.id && <Detail me={me} yearId={yearId} trip={t} onChanged={reload} />}
                </li>
              ))}
            </ul>
          ))}
      </section>
      {canManageTrips(me) && <CreateForm yearId={yearId} campusId={campusId} onSaved={reload} />}
      {canSeeTrips(me) && <TripReportPanel yearId={yearId} />}
    </>
  );
}

function CreateForm({
  yearId,
  campusId,
  onSaved,
}: {
  yearId: string;
  campusId: string;
  onSaved: () => void;
}) {
  const session = useApiSession();
  const [chains] = useApiResource<WorkflowChain[]>(`/api/v1/campuses/${campusId}/workflow-chains`);
  const [chainId, setChainId] = useState('');
  const [name, setName] = useState('');
  const [destination, setDestination] = useState('');
  const [day, setDay] = useState('');
  const [deadline, setDeadline] = useState('');
  const [cost, setCost] = useState('0');
  const [seats, setSeats] = useState('');
  const [declaration, setDeclaration] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const paise = rupeesToPaise(cost);
  async function add() {
    setError(null);
    try {
      await apiRequest(session, `/api/v1/academic-years/${yearId}/trips`, {
        method: 'POST',
        body: {
          name: name.trim(),
          destination: destination.trim(),
          tripDate: day,
          consentDeadline: deadline,
          costPaise: paise,
          capacity: seats ? Number(seats) : undefined,
          requiresDeclaration: declaration || undefined,
          chainId: chainId || undefined,
        },
      });
      setName('');
      setDestination('');
      setDay('');
      setDeadline('');
      setCost('0');
      setSeats('');
      setDeclaration(false);
      setChainId('');
      onSaved();
    } catch (e) {
      setError(message(e));
    }
  }
  return (
    <section aria-labelledby="new-trip-h">
      <h2 id="new-trip-h">Plan a trip</h2>
      <div className="form form--inline">
        <Field label="Trip name">
          {(p) => <input {...p} value={name} onChange={(e) => setName(e.target.value)} />}
        </Field>
        <Field label="Destination">
          {(p) => <input {...p} value={destination} onChange={(e) => setDestination(e.target.value)} />}
        </Field>
        <Field label="Trip date">
          {(p) => <input {...p} type="date" value={day} onChange={(e) => setDay(e.target.value)} />}
        </Field>
        <Field label="Consent needed by">
          {(p) => <input {...p} type="date" value={deadline} onChange={(e) => setDeadline(e.target.value)} />}
        </Field>
        <Field label="Cost per child (rupees)">
          {(p) => <input {...p} inputMode="decimal" value={cost} onChange={(e) => setCost(e.target.value)} />}
        </Field>
        <Field label="Seats" hint="Leave empty for no limit">
          {(p) => (
            <input {...p} inputMode="numeric" value={seats} onChange={(e) => setSeats(e.target.value)} />
          )}
        </Field>
        {chains.status === 'ready' && Array.isArray(chains.data) && chains.data.length > 0 && (
          <Field label="Approval chain" hint="Optional. Families hear of the trip only once it is approved">
            {(p) => (
              <select {...p} value={chainId} onChange={(e) => setChainId(e.target.value)}>
                <option value="">No approval needed</option>
                {chains.data.map((c) => (
                  <option key={c.id} value={c.id}>
                    {c.name} ({c.steps.map((st) => st.label).join(', then ')})
                  </option>
                ))}
              </select>
            )}
          </Field>
        )}
        <p>
          <label>
            <input type="checkbox" checked={declaration} onChange={(e) => setDeclaration(e.target.checked)} />{' '}
            Ask guardians for a signed consent with a medical declaration
          </label>
        </p>
      </div>
      {error && (
        <p className="notice" role="alert">
          {error}
        </p>
      )}
      <p className="form__actions">
        <Button
          variant="primary"
          disabled={
            name.trim().length < 2 ||
            destination.trim().length < 2 ||
            !day ||
            !deadline ||
            paise === null ||
            (seats !== '' && !(Number(seats) >= 1))
          }
          onClick={() => void add()}
        >
          Plan trip
        </Button>
      </p>
    </section>
  );
}

function Detail({
  me,
  yearId,
  trip,
  onChanged,
}: {
  me: Me;
  yearId: string;
  trip: Trip;
  onChanged: () => void;
}) {
  const session = useApiSession();
  const [people, reload] = useApiResource<TripParticipant[]>(`/api/v1/trips/${trip.id}/participants`);
  const [error, setError] = useState<string | null>(null);
  const open = trip.status === 'PLANNED';
  const started = trip.tripDate <= todayIst();

  async function run(path: string, body?: unknown) {
    setError(null);
    try {
      await apiRequest(session, path, { method: 'POST', body });
      reload();
      onChanged();
      return true;
    } catch (e) {
      setError(message(e));
      return false;
    }
  }

  return (
    <div>
      {error && (
        <p className="notice" role="alert">
          {error}
        </p>
      )}
      {people.status === 'loading' && <LoadingState label="Loading list" />}
      {people.status === 'error' && <ErrorState error={people.error} onRetry={reload} />}
      {people.status === 'ready' &&
        (people.data.length === 0 ? (
          <p className="muted">Nobody invited yet.</p>
        ) : (
          <ul className="plain-list" aria-label={`Students on ${trip.name}`}>
            {people.data.map((p) => (
              <li key={p.id}>
                {p.name} <span className="muted">{CONSENT[p.consent]}</span>{' '}
                {open && canManageTrips(me) && (
                  <Button
                    variant="quiet"
                    onClick={() => void run(`/api/v1/trip-participants/${p.id}/remove`)}
                  >
                    {`Take ${p.name} off`}
                  </Button>
                )}
                {open && canCountHeads(me) && started && p.consent === 'GIVEN' && (
                  <>
                    {p.departed ? (
                      <span>Left</span>
                    ) : (
                      <Button
                        variant="quiet"
                        onClick={() =>
                          void run(`/api/v1/trips/${trip.id}/headcount`, {
                            studentId: p.studentId,
                            checkpoint: 'DEPARTED',
                          })
                        }
                      >
                        {`${p.name} left`}
                      </Button>
                    )}{' '}
                    {p.returned ? (
                      <span>Back</span>
                    ) : (
                      p.departed && (
                        <Button
                          variant="quiet"
                          onClick={() =>
                            void run(`/api/v1/trips/${trip.id}/headcount`, {
                              studentId: p.studentId,
                              checkpoint: 'RETURNED',
                            })
                          }
                        >
                          {`${p.name} is back`}
                        </Button>
                      )
                    )}
                  </>
                )}
              </li>
            ))}
          </ul>
        ))}
      {open && <Safety me={me} trip={trip} />}
      {open && canManageTrips(me) && (
        <>
          <Invite
            yearId={yearId}
            onInvite={(id) => run(`/api/v1/trips/${trip.id}/participants`, { studentIds: [id] })}
          />
          {trip.costPaise > 0 && has(me, 'group_admin', 'finance_officer') && <InvoiceFee trip={trip} />}
          <p>
            {started && (
              <Button variant="quiet" onClick={() => void run(`/api/v1/trips/${trip.id}/complete`)}>
                {`Mark ${trip.name} complete`}
              </Button>
            )}{' '}
            <Button variant="quiet" onClick={() => void run(`/api/v1/trips/${trip.id}/cancel`)}>
              {`Cancel ${trip.name}`}
            </Button>
          </p>
        </>
      )}
    </div>
  );
}

function Invite({ yearId, onInvite }: { yearId: string; onInvite: (studentId: string) => Promise<boolean> }) {
  const [query, setQuery] = useState('');
  const [submitted, setSubmitted] = useState('');
  const [found] = useApiResource<{ students: StudentListItem[] }>(
    submitted ? `/api/v1/academic-years/${yearId}/students?limit=8&q=${encodeURIComponent(submitted)}` : null,
  );
  return (
    <div>
      <div className="form form--inline">
        <Field label="Find a child to invite">
          {(p) => <input {...p} value={query} onChange={(e) => setQuery(e.target.value)} />}
        </Field>
        <Button disabled={query.trim().length < 2} onClick={() => setSubmitted(query.trim())}>
          Search
        </Button>
      </div>
      {found.status === 'ready' && (
        <ul className="plain-list">
          {found.data.students.map((s) => (
            <li key={s.id}>
              {s.displayName}{' '}
              <Button
                variant="quiet"
                onClick={() => {
                  void onInvite(s.id).then((ok) => {
                    if (ok) {
                      setSubmitted('');
                      setQuery('');
                    }
                  });
                }}
              >{`Invite ${s.displayName}`}</Button>
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}

/** Bills the trip fee to the children whose guardians said yes. Safe to press again: nobody is billed twice. */
function Safety({ me, trip }: { me: Me; trip: Trip }) {
  const session = useApiSession();
  const manage = canManageTrips(me);
  const [ready, reload] = useApiResource<TripReadiness>(`/api/v1/trips/${trip.id}/readiness`);
  const [staff] = useApiResource<StaffMember[]>(manage ? '/api/v1/staff' : null);
  const [risk, setRisk] = useState('');
  const [ratio, setRatio] = useState('10');
  const [line, setLine] = useState('');
  const [who, setWho] = useState('');
  const [role, setRole] = useState('ATTENDANT');
  const [sheet, setSheet] = useState<TripDaySheet | null>(null);
  const [note, setNote] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);

  async function call(method: string, path: string, body?: unknown) {
    setError(null);
    setNote(null);
    try {
      const r = await apiRequest<unknown>(session, path, { method, body });
      reload();
      return r;
    } catch (e) {
      setError(message(e));
      return undefined;
    }
  }

  async function remind() {
    const r = (await call('POST', `/api/v1/trips/${trip.id}/remind-consent`, {})) as
      { guardians: number } | undefined;
    if (r) setNote(r.guardians === 0 ? 'Nobody to remind today.' : `Reminded ${r.guardians} guardians.`);
  }

  async function openSheet() {
    setError(null);
    try {
      setSheet(await apiRequest<TripDaySheet>(session, `/api/v1/trips/${trip.id}/day-sheet`));
    } catch (e) {
      setError(message(e));
    }
  }

  if (ready.status !== 'ready') return null;
  const r = ready.data;
  const ratioN = Number(ratio);
  const canSave =
    risk.trim().length >= 20 &&
    Number.isInteger(ratioN) &&
    ratioN >= 1 &&
    ratioN <= 60 &&
    line.trim().length >= 5;
  return (
    <section aria-label={`Safety for ${trip.name}`}>
      <h3>Safety</h3>
      {error && (
        <p className="notice" role="alert">
          {error}
        </p>
      )}
      {note && <p role="status">{note}</p>}
      <div role="status">
        {r.ready ? 'Ready to go.' : 'Not ready yet:'}
        {!r.ready && (
          <ul className="plain-list">
            {r.problems.map((p) => (
              <li key={p}>{p}</li>
            ))}
          </ul>
        )}
      </div>
      <p className="muted">
        {r.consenting} with consent, {r.staffNeeded} adults needed, {r.staff.length} named.
      </p>
      {r.staff.length > 0 && (
        <ul className="plain-list" aria-label="Staff on the trip">
          {r.staff.map((s) => (
            <li key={s.staffId}>
              {s.name} ({s.role === 'LEAD' ? 'lead' : 'attendant'}){' '}
              {manage && (
                <Button
                  variant="quiet"
                  onClick={() => void call('DELETE', `/api/v1/trips/${trip.id}/staff/${s.staffId}`)}
                >
                  {`Take ${s.name} off the trip`}
                </Button>
              )}
            </li>
          ))}
        </ul>
      )}
      {r.plan && (
        <p>
          Emergency line: {r.plan.emergencyLine}. One adult for up to {r.plan.maxStudentsPerStaff} children.
        </p>
      )}
      {manage && (
        <>
          <form
            className="form"
            aria-label={`Plan for ${trip.name}`}
            onSubmit={(e) => {
              e.preventDefault();
              void call('PUT', `/api/v1/trips/${trip.id}/plan`, {
                riskAssessment: risk.trim(),
                maxStudentsPerStaff: ratioN,
                emergencyLine: line.trim(),
              });
            }}
          >
            <Field label="Risk assessment" hint="At least 20 characters." required>
              {(p) => (
                <textarea {...p} value={risk} maxLength={4000} onChange={(e) => setRisk(e.target.value)} />
              )}
            </Field>
            <Field label="Children per adult" required>
              {(p) => (
                <input {...p} inputMode="numeric" value={ratio} onChange={(e) => setRatio(e.target.value)} />
              )}
            </Field>
            <Field label="Emergency phone line" required>
              {(p) => <input {...p} value={line} maxLength={40} onChange={(e) => setLine(e.target.value)} />}
            </Field>
            <Button type="submit" variant="secondary" disabled={!canSave}>
              Save safety plan
            </Button>
          </form>
          <div className="form form--inline">
            <Field label="Staff member">
              {(p) => (
                <select {...p} value={who} onChange={(e) => setWho(e.target.value)}>
                  <option value="">Choose staff</option>
                  {staff.status === 'ready' &&
                    staff.data
                      .filter((s) => s.status === 'ACTIVE')
                      .map((s) => (
                        <option key={s.personId} value={s.personId}>
                          {s.name}
                        </option>
                      ))}
                </select>
              )}
            </Field>
            <Field label="Part">
              {(p) => (
                <select {...p} value={role} onChange={(e) => setRole(e.target.value)}>
                  <option value="ATTENDANT">Attendant</option>
                  <option value="LEAD">Lead</option>
                </select>
              )}
            </Field>
            <Button
              variant="secondary"
              disabled={!who}
              onClick={() => void call('POST', `/api/v1/trips/${trip.id}/staff`, { staffId: who, role })}
            >
              Add to trip
            </Button>
          </div>
          {r.awaitingAnswer > 0 && (
            <p>
              <Button variant="quiet" onClick={() => void remind()}>
                {`Remind guardians who have not answered (${r.awaitingAnswer})`}
              </Button>
            </p>
          )}
        </>
      )}
      <p>
        <Button variant="quiet" onClick={() => void openSheet()}>
          {`Show day sheet for ${trip.name}`}
        </Button>
      </p>
      {sheet && (
        <div aria-label="Day sheet">
          <p>
            {sheet.tripName}, {sheet.destination}, {formatDay(sheet.tripDate)}. Emergency line:{' '}
            {sheet.emergencyLine ?? 'not set'}.
          </p>
          {sheet.children.length === 0 ? (
            <p className="muted">No children with consent yet.</p>
          ) : (
            <ul className="plain-list">
              {sheet.children.map((c) => (
                <li key={c.studentId}>
                  {c.name}
                  {c.guardians.length > 0 &&
                    `: ${c.guardians.map((g) => `${g.name} ${g.mobile ?? 'no number'}`).join(', ')}`}
                  {c.emergencyFlag && <strong>{` Alert: ${c.emergencyFlag}.`}</strong>}
                  {c.medicalDeclaration && (
                    <span className="muted">{` Health: ${c.medicalDeclaration}. Day phone: ${c.emergencyPhone ?? 'none'}.`}</span>
                  )}
                </li>
              ))}
            </ul>
          )}
        </div>
      )}
    </section>
  );
}

function InvoiceFee({ trip }: { trip: Trip }) {
  const session = useApiSession();
  const [dueOn, setDueOn] = useState(trip.tripDate);
  const [result, setResult] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  async function invoice() {
    setError(null);
    setResult(null);
    setBusy(true);
    try {
      const r = await apiRequest<{
        invoiced: number;
        alreadyInvoiced: number;
        withoutConsent: number;
        totalPaise: number;
      }>(session, `/api/v1/trips/${trip.id}/invoices`, { method: 'POST', body: { dueOn } });
      setResult(
        `Invoiced ${r.invoiced} ${r.invoiced === 1 ? 'child' : 'children'} (${formatPaise(r.totalPaise)}). ` +
          `${r.alreadyInvoiced} already invoiced, ${r.withoutConsent} without consent.`,
      );
    } catch (e) {
      setError(message(e));
    } finally {
      setBusy(false);
    }
  }
  return (
    <div>
      <div className="form form--inline">
        <Field
          label={`Fee due on (${trip.name})`}
          hint={`${formatPaise(trip.costPaise)} per child, on or before the trip day`}
        >
          {(p) => (
            <input
              {...p}
              type="date"
              max={trip.tripDate}
              value={dueOn}
              onChange={(e) => setDueOn(e.target.value)}
            />
          )}
        </Field>
        <Button variant="secondary" busy={busy} disabled={dueOn === ''} onClick={() => void invoice()}>
          {`Invoice the fee for ${trip.name}`}
        </Button>
      </div>
      {result && <p role="status">{result}</p>}
      {error && (
        <p className="notice" role="alert">
          {error}
        </p>
      )}
    </div>
  );
}
