import { useState, type FormEvent } from 'react';
import { ApiError, apiRequest } from '../api/client';
import { useApiSession } from '../app/session';
import { Button } from '../components/Button';
import { Field } from '../components/Field';

export interface CustomRole {
  id: string;
  roleKey: string;
  name: string;
  description: string | null;
  permissions: string[];
  holders: number;
}
export interface CustomRoleCatalog {
  permissions: { key: string; label: string }[];
  roles: CustomRole[];
}

const message = (e: unknown) => (e instanceof ApiError ? e.detail : 'Something went wrong. Try again.');

/** M01: the school's own roles, built from everyday permissions. Money, roles, settings and restricted records are not on offer. */
export function CustomRoles({ catalog, onChanged }: { catalog: CustomRoleCatalog; onChanged: () => void }) {
  const session = useApiSession();
  const [editing, setEditing] = useState<string | 'new' | null>(null);
  const [name, setName] = useState('');
  const [description, setDescription] = useState('');
  const [picked, setPicked] = useState<string[]>([]);
  const [error, setError] = useState<string | null>(null);

  function open(r: CustomRole | null) {
    setEditing(r ? r.id : 'new');
    setName(r?.name ?? '');
    setDescription(r?.description ?? '');
    setPicked(r?.permissions ?? []);
    setError(null);
  }

  async function post(path: string, body?: unknown) {
    setError(null);
    try {
      await apiRequest(session, path, { method: 'POST', body });
      onChanged();
      return true;
    } catch (e) {
      setError(message(e));
      return false;
    }
  }

  async function save(e: FormEvent) {
    e.preventDefault();
    if (name.trim().length < 3) return setError('Give the role a name of at least 3 letters.');
    if (picked.length === 0) return setError('Choose at least one thing this role may do.');
    const path = editing === 'new' ? '/api/v1/custom-roles' : `/api/v1/custom-roles/${editing}`;
    if (await post(path, { name: name.trim(), description: description.trim(), permissions: picked }))
      setEditing(null);
  }

  const toggle = (k: string) => setPicked((p) => (p.includes(k) ? p.filter((x) => x !== k) : [...p, k]));

  return (
    <section className="section" aria-labelledby="custom-roles-h">
      <h2 id="custom-roles-h" className="section__title">
        Your own roles
      </h2>
      <p className="muted">
        Make a role for work the standard roles do not fit. A role can only read, record and request; it can
        never touch fees, roles, settings or health and safeguarding records. Give it to staff for one campus
        above.
      </p>
      {error && <p role="alert">{error}</p>}
      {catalog.roles.length === 0 && <p className="muted">No roles of your own yet.</p>}
      <ul className="list">
        {catalog.roles.map((r) => (
          <li key={r.id} className="list__item">
            <strong>{r.name}</strong>
            {r.description ? ` — ${r.description}` : ''}
            <div className="muted">
              {r.permissions.map((k) => catalog.permissions.find((p) => p.key === k)?.label ?? k).join('; ')}
            </div>
            <div className="muted">
              {r.holders === 0 ? 'Nobody has this role.' : `${r.holders} with this role.`}
            </div>
            <Button variant="secondary" onClick={() => open(r)}>{`Edit ${r.name}`}</Button>{' '}
            <Button
              variant="secondary"
              disabled={r.holders > 0}
              onClick={() => void post(`/api/v1/custom-roles/${r.id}/retire`)}
            >
              {`Retire ${r.name}`}
            </Button>
          </li>
        ))}
      </ul>
      {editing === null ? (
        <Button onClick={() => open(null)}>New role</Button>
      ) : (
        <form className="form" onSubmit={save} noValidate>
          <Field label="Role name">
            {(p) => <input {...p} value={name} maxLength={60} onChange={(e) => setName(e.target.value)} />}
          </Field>
          <Field label="What it is for (optional)">
            {(p) => (
              <input
                {...p}
                value={description}
                maxLength={300}
                onChange={(e) => setDescription(e.target.value)}
              />
            )}
          </Field>
          <fieldset>
            <legend>This role may</legend>
            {catalog.permissions.map((p) => (
              <label key={p.key} className="check">
                <input type="checkbox" checked={picked.includes(p.key)} onChange={() => toggle(p.key)} />{' '}
                {p.label}
              </label>
            ))}
          </fieldset>
          <div className="form__actions">
            <Button type="submit">Save role</Button>
            <Button variant="secondary" onClick={() => setEditing(null)}>
              Cancel
            </Button>
          </div>
        </form>
      )}
    </section>
  );
}
