import { useState } from 'react';
import { ApiError, apiRequest } from '../api/client';
import type { UnitResource } from '../api/types';
import { useApiSession } from '../app/session';
import { useApiResource } from '../app/useApiResource';
import { Button } from '../components/Button';
import { Field } from '../components/Field';

const KINDS: Record<UnitResource['kind'], string> = {
  LINK: 'Web link',
  VIDEO: 'Video',
  BOOK: 'Book or chapter',
  WORKSHEET: 'Worksheet',
  OTHER: 'Other',
};
const message = (e: unknown) => (e instanceof ApiError ? e.detail : 'Something went wrong. Try again.');

/** M07: teaching resources for one unit. Teachers add, the person who added one (or a curriculum manager) takes it down. */
export function UnitResources({
  unitId,
  unitTitle,
  canWrite,
}: {
  unitId: string;
  unitTitle: string;
  canWrite: boolean;
}) {
  const session = useApiSession();
  const [list, reload] = useApiResource<UnitResource[]>(`/api/v1/curriculum-units/${unitId}/resources`);
  const [kind, setKind] = useState<UnitResource['kind']>('LINK');
  const [title, setTitle] = useState('');
  const [url, setUrl] = useState('');
  const [note, setNote] = useState('');
  const [problem, setProblem] = useState<string | null>(null);
  const needsUrl = kind === 'LINK' || kind === 'VIDEO';
  const ok = title.trim().length >= 3 && (!needsUrl || /^https:\/\/\S+$/.test(url.trim()));

  async function add() {
    setProblem(null);
    try {
      await apiRequest(session, `/api/v1/curriculum-units/${unitId}/resources`, {
        method: 'POST',
        body: { kind, title: title.trim(), url: url.trim() || null, note: note.trim() || null },
      });
      setTitle('');
      setUrl('');
      setNote('');
      reload();
    } catch (e) {
      setProblem(message(e));
    }
  }

  async function remove(r: UnitResource) {
    setProblem(null);
    try {
      await apiRequest(session, `/api/v1/curriculum-unit-resources/${r.id}`, { method: 'DELETE' });
      reload();
    } catch (e) {
      setProblem(message(e));
    }
  }

  const items = list.status === 'ready' && Array.isArray(list.data) ? list.data : [];
  return (
    <section aria-label={`Resources for ${unitTitle}`}>
      <h4>Resources</h4>
      {items.length === 0 ? (
        <p className="muted">No resources yet.</p>
      ) : (
        <ul className="plain-list">
          {items.map((r) => (
            <li key={r.id}>
              {r.url ? (
                <a href={r.url} target="_blank" rel="noopener noreferrer">
                  {r.title}
                </a>
              ) : (
                <strong>{r.title}</strong>
              )}{' '}
              <span className="muted">
                {KINDS[r.kind]}, added by {r.addedBy}
                {r.note ? `. ${r.note}` : ''}
              </span>{' '}
              {r.mine && (
                <Button variant="quiet" onClick={() => void remove(r)}>
                  {`Take down ${r.title}`}
                </Button>
              )}
            </li>
          ))}
        </ul>
      )}
      {canWrite && (
        <div className="form form--inline">
          <Field label="Kind of resource">
            {(p) => (
              <select {...p} value={kind} onChange={(e) => setKind(e.target.value as UnitResource['kind'])}>
                {Object.entries(KINDS).map(([k, v]) => (
                  <option key={k} value={k}>
                    {v}
                  </option>
                ))}
              </select>
            )}
          </Field>
          <Field label="Resource title">
            {(p) => <input {...p} value={title} onChange={(e) => setTitle(e.target.value)} />}
          </Field>
          <Field label="Address" hint={needsUrl ? 'Starts with https://' : 'Optional'}>
            {(p) => <input {...p} value={url} onChange={(e) => setUrl(e.target.value)} />}
          </Field>
          <Field label="Resource note (optional)">
            {(p) => <input {...p} value={note} onChange={(e) => setNote(e.target.value)} />}
          </Field>
          <Button variant="secondary" disabled={!ok} onClick={() => void add()}>
            Add the resource
          </Button>
        </div>
      )}
      {problem && <p role="alert">{problem}</p>}
    </section>
  );
}
