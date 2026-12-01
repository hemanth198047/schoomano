import { useState } from 'react';
import { ApiError, apiRequest } from '../api/client';
import type { RetiredTransport, TransportRoute, TransportStop, Vehicle } from '../api/types';
import { useApiSession } from '../app/session';
import { useApiResource } from '../app/useApiResource';
import { Button } from '../components/Button';
import { Field } from '../components/Field';

const short = (t: string) => t.slice(0, 5);
const message = (e: unknown) => (e instanceof ApiError ? e.detail : 'Something went wrong. Try again.');

/** Runs one change, keeps the office's reason when the server turns it down, and tells the page to reload when it works. */
function useChange(onSaved: () => void) {
  const session = useApiSession();
  const [error, setError] = useState<string | null>(null);
  async function run(path: string, method: 'POST' | 'PUT' | 'DELETE', body: unknown, after?: () => void) {
    setError(null);
    try {
      await apiRequest(session, path, { method, body });
      after?.();
      onSaved();
    } catch (e) {
      setError(message(e));
    }
  }
  return { error, run };
}

function Problem({ error }: { error: string | null }) {
  return error ? (
    <p className="notice" role="alert">
      {error}
    </p>
  ) : null;
}

export function StopRow({
  stop,
  first,
  last,
  onSaved,
}: {
  stop: TransportStop;
  first: boolean;
  last: boolean;
  onSaved: () => void;
}) {
  const { error, run } = useChange(onSaved);
  const [editing, setEditing] = useState(false);
  const [name, setName] = useState(stop.name);
  const [time, setTime] = useState(short(stop.pickupTime));
  return (
    <li>
      {short(stop.pickupTime)} {stop.name}{' '}
      <Button
        variant="quiet"
        disabled={first}
        onClick={() => void run(`/api/v1/route-stops/${stop.id}/move`, 'POST', { direction: 'UP' })}
      >
        Move {stop.name} up
      </Button>{' '}
      <Button
        variant="quiet"
        disabled={last}
        onClick={() => void run(`/api/v1/route-stops/${stop.id}/move`, 'POST', { direction: 'DOWN' })}
      >
        Move {stop.name} down
      </Button>{' '}
      <Button variant="quiet" onClick={() => setEditing(!editing)}>
        Edit {stop.name}
      </Button>{' '}
      <Button variant="quiet" onClick={() => void run(`/api/v1/route-stops/${stop.id}`, 'DELETE', undefined)}>
        Remove {stop.name}
      </Button>
      {editing && (
        <div>
          <div className="form form--inline">
            <Field label={`Name of ${stop.name}`}>
              {(p) => <input {...p} value={name} onChange={(e) => setName(e.target.value)} />}
            </Field>
            <Field label={`Pick-up time at ${stop.name}`}>
              {(p) => <input {...p} type="time" value={time} onChange={(e) => setTime(e.target.value)} />}
            </Field>
          </div>
          <p className="form__actions">
            <Button
              disabled={name.trim().length < 2 || time === ''}
              onClick={() =>
                void run(
                  `/api/v1/route-stops/${stop.id}`,
                  'PUT',
                  { name: name.trim(), pickupTime: time },
                  () => setEditing(false),
                )
              }
            >
              Save {stop.name}
            </Button>
          </p>
        </div>
      )}
      <Problem error={error} />
    </li>
  );
}

export function RouteEditor({
  route,
  vehicles,
  onSaved,
}: {
  route: TransportRoute;
  vehicles: Vehicle[];
  onSaved: () => void;
}) {
  const { error, run } = useChange(onSaved);
  const [open, setOpen] = useState(false);
  const [name, setName] = useState(route.name);
  const [vehicleId, setVehicleId] = useState(route.vehicleId ?? '');
  const [driver, setDriver] = useState(route.driverName);
  const [phone, setPhone] = useState(route.driverPhone ?? '');
  return (
    <div>
      <p className="form__actions">
        <Button variant="quiet" onClick={() => setOpen(!open)}>
          Edit {route.name}
        </Button>{' '}
        <Button
          variant="quiet"
          onClick={() => void run(`/api/v1/routes/${route.id}/retire`, 'POST', undefined)}
        >
          Retire {route.name}
        </Button>
      </p>
      {open && (
        <div>
          <div className="form form--inline">
            <Field label={`Name of ${route.name}`}>
              {(p) => <input {...p} value={name} onChange={(e) => setName(e.target.value)} />}
            </Field>
            <Field label={`Vehicle of ${route.name}`}>
              {(p) => (
                <select {...p} value={vehicleId} onChange={(e) => setVehicleId(e.target.value)}>
                  <option value="">No vehicle</option>
                  {vehicles.map((v) => (
                    <option key={v.id} value={v.id}>
                      {v.registration} ({v.capacity} seats)
                    </option>
                  ))}
                </select>
              )}
            </Field>
            <Field label={`Driver of ${route.name}`}>
              {(p) => <input {...p} value={driver} onChange={(e) => setDriver(e.target.value)} />}
            </Field>
            <Field label={`Driver phone of ${route.name}`} hint="Optional, digits only">
              {(p) => (
                <input {...p} inputMode="tel" value={phone} onChange={(e) => setPhone(e.target.value)} />
              )}
            </Field>
          </div>
          <p className="form__actions">
            <Button
              disabled={name.trim().length < 2 || driver.trim().length < 2}
              onClick={() =>
                void run(
                  `/api/v1/routes/${route.id}`,
                  'PUT',
                  {
                    name: name.trim(),
                    vehicleId: vehicleId || null,
                    driverName: driver.trim(),
                    driverPhone: phone.trim() || null,
                  },
                  () => setOpen(false),
                )
              }
            >
              Save {route.name}
            </Button>
          </p>
        </div>
      )}
      <Problem error={error} />
    </div>
  );
}

/** Retired vehicles and routes, with a way to bring each back. A route needs its vehicle running again first. */
export function RetiredList({ campusId, onSaved }: { campusId: string; onSaved: () => void }) {
  const [retired, reload] = useApiResource<RetiredTransport>(
    `/api/v1/campuses/${campusId}/retired-transport`,
  );
  const { error, run } = useChange(() => {
    reload();
    onSaved();
  });
  if (retired.status !== 'ready') return null;
  const { vehicles, routes } = retired.data;
  if (vehicles.length === 0 && routes.length === 0) return null;
  return (
    <section aria-labelledby="retired-h">
      <h2 id="retired-h">Retired</h2>
      <ul className="plain-list" aria-label="Retired vehicles and routes">
        {vehicles.map((v) => (
          <li key={v.id}>
            Vehicle {v.registration}{' '}
            <Button
              variant="quiet"
              onClick={() => void run(`/api/v1/vehicles/${v.id}/restore`, 'POST', undefined)}
            >
              Bring back {v.registration}
            </Button>
          </li>
        ))}
        {routes.map((r) => (
          <li key={r.id}>
            Route {r.name}{' '}
            <Button
              variant="quiet"
              onClick={() => void run(`/api/v1/routes/${r.id}/restore`, 'POST', undefined)}
            >
              Bring back {r.name}
            </Button>
          </li>
        ))}
      </ul>
      <Problem error={error} />
    </section>
  );
}

export function VehicleList({ vehicles, onSaved }: { vehicles: Vehicle[]; onSaved: () => void }) {
  if (vehicles.length === 0) return null;
  return (
    <section aria-labelledby="vehicles-h">
      <h2 id="vehicles-h">Vehicles</h2>
      <ul className="plain-list" aria-label="Vehicles">
        {vehicles.map((v) => (
          <VehicleRow key={v.id} vehicle={v} onSaved={onSaved} />
        ))}
      </ul>
    </section>
  );
}

function VehicleRow({ vehicle, onSaved }: { vehicle: Vehicle; onSaved: () => void }) {
  const { error, run } = useChange(onSaved);
  const [open, setOpen] = useState(false);
  const [registration, setRegistration] = useState(vehicle.registration);
  const [seats, setSeats] = useState(String(vehicle.capacity));
  const n = Number(seats);
  return (
    <li>
      <strong>{vehicle.registration}</strong> <span className="muted">{vehicle.capacity} seats</span>{' '}
      <Button variant="quiet" onClick={() => setOpen(!open)}>
        Edit {vehicle.registration}
      </Button>{' '}
      <Button
        variant="quiet"
        onClick={() => void run(`/api/v1/vehicles/${vehicle.id}/retire`, 'POST', undefined)}
      >
        Retire {vehicle.registration}
      </Button>
      {open && (
        <div>
          <div className="form form--inline">
            <Field label={`Registration of ${vehicle.registration}`}>
              {(p) => <input {...p} value={registration} onChange={(e) => setRegistration(e.target.value)} />}
            </Field>
            <Field label={`Seats in ${vehicle.registration}`}>
              {(p) => (
                <input {...p} inputMode="numeric" value={seats} onChange={(e) => setSeats(e.target.value)} />
              )}
            </Field>
          </div>
          <p className="form__actions">
            <Button
              disabled={registration.trim().length < 4 || !Number.isInteger(n) || n < 1 || n > 100}
              onClick={() =>
                void run(
                  `/api/v1/vehicles/${vehicle.id}`,
                  'PUT',
                  { registration: registration.trim(), capacity: n },
                  () => setOpen(false),
                )
              }
            >
              Save {vehicle.registration}
            </Button>
          </p>
        </div>
      )}
      <Problem error={error} />
    </li>
  );
}
