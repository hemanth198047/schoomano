import { useState } from 'react';
import { ApiError, apiRequest } from '../api/client';
import type {
  AcademicStructure,
  Campus,
  HostelOuting,
  HostelResident,
  HostelRollLine,
  HostelRoom,
  Me,
} from '../api/types';
import { useApiSession } from '../app/session';
import { useApiResource } from '../app/useApiResource';
import { Button } from '../components/Button';
import { Field } from '../components/Field';
import { PageHeader } from '../components/PageHeader';
import { StudentFinder } from '../components/StudentFinder';
import { EmptyState, ErrorState, LoadingState } from '../components/States';
import { formatDateTime, localInputToIsoIst } from '../lib/format';

const has = (me: Me, ...keys: string[]) => me.roles.some((r) => keys.includes(r.roleKey));
export const canManageHostel = (me: Me) => has(me, 'warden', 'campus_admin', 'group_admin');
export const canSeeHostel = canManageHostel;
const message = (e: unknown) => (e instanceof ApiError ? e.detail : 'Something went wrong. Try again.');

export function HostelPage({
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
      <PageHeader title="Hostel" lead="Rooms, who sleeps where, who is out, and tonight's roll call." />
      {!canSeeHostel(me) ? (
        <EmptyState title="Not available">
          <p>The hostel is run by the warden and the campus office.</p>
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
            <Body key={campusId} campusId={campusId} />
          )}
        </>
      )}
    </>
  );
}

function Body({ campusId }: { campusId: string }) {
  const session = useApiSession();
  const [rooms, reloadRooms] = useApiResource<HostelRoom[]>(`/api/v1/campuses/${campusId}/hostel/rooms`);
  const [residents, reloadResidents] = useApiResource<HostelResident[]>(
    `/api/v1/campuses/${campusId}/hostel/residents`,
  );
  const [outings, reloadOutings] = useApiResource<HostelOuting[]>(
    `/api/v1/campuses/${campusId}/hostel/outings`,
  );
  const [roll, reloadRoll] = useApiResource<HostelRollLine[]>(
    `/api/v1/campuses/${campusId}/hostel/roll-call`,
  );
  const [structure] = useApiResource<AcademicStructure>(`/api/v1/campuses/${campusId}/academic-structure`);
  const yearId = structure.status === 'ready' ? (structure.data.year?.id ?? null) : null;
  const [error, setError] = useState<string | null>(null);
  const [roomForm, setRoomForm] = useState({ name: '', capacity: '4' });
  const [placing, setPlacing] = useState<string | null>(null);
  const [outFor, setOutFor] = useState<HostelResident | null>(null);
  const [outForm, setOutForm] = useState({ back: '', reason: '' });

  function reloadAll() {
    reloadRooms();
    reloadResidents();
    reloadOutings();
    reloadRoll();
  }
  async function act(fn: () => Promise<unknown>): Promise<boolean> {
    setError(null);
    try {
      await fn();
      reloadAll();
      return true;
    } catch (e) {
      setError(message(e));
      return false;
    }
  }
  const mark = (line: HostelRollLine, status: string) =>
    act(() =>
      apiRequest(session, `/api/v1/campuses/${campusId}/hostel/roll-call`, {
        method: 'PUT',
        body: {
          date: new Date().toLocaleDateString('en-CA', { timeZone: 'Asia/Kolkata' }),
          marks: [{ studentId: line.studentId, status }],
        },
      }),
    );

  return (
    <>
      {error && (
        <p className="notice" role="alert">
          {error}
        </p>
      )}
      <section aria-labelledby="h-rooms">
        <h2 id="h-rooms">Rooms</h2>
        {rooms.status === 'loading' && <LoadingState label="Loading rooms" />}
        {rooms.status === 'error' && <ErrorState error={rooms.error} onRetry={reloadRooms} />}
        {rooms.status === 'ready' &&
          (rooms.data.length === 0 ? (
            <EmptyState title="No hostel rooms yet" />
          ) : (
            <ul className="plain-list">
              {rooms.data.map((r) => (
                <li key={r.id}>
                  <strong>{r.name}</strong>: {r.occupied} of {r.capacity} beds{r.active ? '' : ' (closed)'}{' '}
                  {r.active && r.occupied < r.capacity && (
                    <Button
                      variant="quiet"
                      onClick={() => setPlacing(placing === r.id ? null : r.id)}
                    >{`Place a child in ${r.name}`}</Button>
                  )}
                  {placing === r.id && yearId && (
                    <StudentFinder
                      yearId={yearId}
                      label={`Child for ${r.name}`}
                      actionLabel={(n) => `Place ${n} in ${r.name}`}
                      onPick={async (s) => {
                        const ok = await act(() =>
                          apiRequest(session, `/api/v1/hostel/rooms/${r.id}/allotments`, {
                            method: 'POST',
                            body: { studentId: s.id },
                          }),
                        );
                        if (ok) setPlacing(null);
                        return ok;
                      }}
                    />
                  )}
                </li>
              ))}
            </ul>
          ))}
        <h3>Add a room</h3>
        <div className="form form--inline">
          <Field label="Room name">
            {(p) => (
              <input
                {...p}
                value={roomForm.name}
                maxLength={60}
                onChange={(e) => setRoomForm({ ...roomForm, name: e.target.value })}
              />
            )}
          </Field>
          <Field label="Beds">
            {(p) => (
              <input
                {...p}
                type="number"
                min={1}
                max={30}
                value={roomForm.capacity}
                onChange={(e) => setRoomForm({ ...roomForm, capacity: e.target.value })}
              />
            )}
          </Field>
        </div>
        <p className="form__actions">
          <Button
            variant="primary"
            disabled={roomForm.name.trim().length < 1 || Number(roomForm.capacity) < 1}
            onClick={() =>
              void act(async () => {
                await apiRequest(session, `/api/v1/campuses/${campusId}/hostel/rooms`, {
                  method: 'POST',
                  body: { name: roomForm.name.trim(), capacity: Number(roomForm.capacity) },
                });
                setRoomForm({ name: '', capacity: '4' });
              })
            }
          >
            Add room
          </Button>
        </p>
      </section>

      <section aria-labelledby="h-res">
        <h2 id="h-res">Boarders</h2>
        {residents.status === 'ready' &&
          (residents.data.length === 0 ? (
            <EmptyState title="No boarders yet" />
          ) : (
            <ul className="plain-list">
              {residents.data.map((r) => (
                <li key={r.allotmentId}>
                  {r.student}, {r.room}
                  {r.outNow ? ' (out)' : ''}{' '}
                  {!r.outNow && (
                    <Button
                      variant="quiet"
                      onClick={() => setOutFor(outFor?.studentId === r.studentId ? null : r)}
                    >{`Sign ${r.student} out`}</Button>
                  )}{' '}
                  <Button
                    variant="quiet"
                    onClick={() =>
                      void act(() =>
                        apiRequest(session, `/api/v1/hostel/allotments/${r.allotmentId}/end`, {
                          method: 'POST',
                        }),
                      )
                    }
                  >
                    {`End room for ${r.student}`}
                  </Button>
                </li>
              ))}
            </ul>
          ))}
        {outFor && (
          <fieldset>
            <legend>{`Sign ${outFor.student} out`}</legend>
            <div className="form form--inline">
              <Field label="Expected back">
                {(p) => (
                  <input
                    {...p}
                    type="datetime-local"
                    value={outForm.back}
                    onChange={(e) => setOutForm({ ...outForm, back: e.target.value })}
                  />
                )}
              </Field>
              <Field label="Reason">
                {(p) => (
                  <input
                    {...p}
                    value={outForm.reason}
                    maxLength={200}
                    onChange={(e) => setOutForm({ ...outForm, reason: e.target.value })}
                  />
                )}
              </Field>
            </div>
            <p className="form__actions">
              <Button
                variant="primary"
                disabled={!outForm.back || outForm.reason.trim().length < 2}
                onClick={() =>
                  void act(async () => {
                    await apiRequest(session, `/api/v1/students/${outFor.studentId}/hostel/outings`, {
                      method: 'POST',
                      body: { expectedBack: localInputToIsoIst(outForm.back), reason: outForm.reason.trim() },
                    });
                    setOutFor(null);
                    setOutForm({ back: '', reason: '' });
                  })
                }
              >
                Sign out
              </Button>
            </p>
          </fieldset>
        )}
      </section>

      <section aria-labelledby="h-out">
        <h2 id="h-out">Out now</h2>
        {outings.status === 'ready' &&
          (outings.data.length === 0 ? (
            <EmptyState title="Everyone is in" />
          ) : (
            <ul className="plain-list">
              {outings.data.map((o) => (
                <li key={o.id}>
                  <strong>{o.student}</strong>: {o.reason}, back by {formatDateTime(o.expectedBack)}
                  {o.late ? ' (late)' : ''}{' '}
                  <Button
                    variant="quiet"
                    onClick={() =>
                      void act(() =>
                        apiRequest(session, `/api/v1/hostel/outings/${o.id}/back`, { method: 'POST' }),
                      )
                    }
                  >
                    {`${o.student} is back`}
                  </Button>
                </li>
              ))}
            </ul>
          ))}
      </section>

      <section aria-labelledby="h-roll">
        <h2 id="h-roll">Tonight's roll call</h2>
        {roll.status === 'ready' &&
          (roll.data.length === 0 ? (
            <EmptyState title="No boarders to call" />
          ) : (
            <ul className="plain-list">
              {roll.data.map((l) => (
                <li key={l.studentId}>
                  {l.student} ({l.room}):{' '}
                  <strong>{l.status ?? (l.outNow ? 'Out, not yet marked' : 'Not marked')}</strong>{' '}
                  <Button
                    variant="quiet"
                    onClick={() => void mark(l, 'PRESENT')}
                  >{`${l.student} present`}</Button>{' '}
                  <Button variant="quiet" onClick={() => void mark(l, 'OUT')}>{`${l.student} out`}</Button>{' '}
                  <Button
                    variant="quiet"
                    onClick={() => void mark(l, 'ABSENT')}
                  >{`${l.student} absent`}</Button>
                </li>
              ))}
            </ul>
          ))}
      </section>
    </>
  );
}
