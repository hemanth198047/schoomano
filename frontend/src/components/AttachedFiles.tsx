import { useState } from 'react';
import { ApiError, apiBlob, apiRequest } from '../api/client';
import type { AttachedFile } from '../api/types';
import { useApiSession } from '../app/session';
import { useApiResource } from '../app/useApiResource';
import { Button } from './Button';
import { Field } from './Field';

const message = (e: unknown) => (e instanceof ApiError ? e.detail : 'Something went wrong. Try again.');

/**
 * B163: a button that opens the files kept with a record (up to five PDF, PNG or JPEG files of 5 MB). `path` is the record's
 * `.../files` endpoint; people who may only read it get no upload field.
 */
export function AttachedFiles({ path, what, canAdd }: { path: string; what: string; canAdd: boolean }) {
  const [open, setOpen] = useState(false);
  return (
    <div>
      <Button variant="quiet" onClick={() => setOpen(!open)} aria-expanded={open}>
        {`Files for ${what}`}
      </Button>
      {open && <Files path={path} what={what} canAdd={canAdd} />}
    </div>
  );
}

function Files({ path, what, canAdd }: { path: string; what: string; canAdd: boolean }) {
  const session = useApiSession();
  const [files, reload] = useApiResource<AttachedFile[]>(path);
  const [error, setError] = useState<string | null>(null);

  async function add(file: File) {
    setError(null);
    try {
      const form = new FormData();
      form.append('file', file);
      await apiRequest(session, path, { method: 'POST', form });
      reload();
    } catch (e) {
      setError(message(e));
    }
  }
  async function download(f: AttachedFile) {
    setError(null);
    try {
      const blob = await apiBlob(session, `${path}/${f.id}`);
      const url = URL.createObjectURL(blob);
      const link = document.createElement('a');
      link.href = url;
      link.download = f.fileName;
      link.click();
      URL.revokeObjectURL(url);
    } catch (e) {
      setError(message(e));
    }
  }
  if (files.status === 'loading') return <p className="muted">Loading…</p>;
  if (files.status === 'error') return <p role="alert">{message(files.error)}</p>;
  return (
    <div>
      {files.data.length === 0 && <p className="muted">No files yet.</p>}
      <ul className="plain-list" aria-label={`Files of ${what}`}>
        {files.data.map((f) => (
          <li key={f.id}>
            <Button variant="quiet" onClick={() => void download(f)}>
              {`Download ${f.fileName}`}
            </Button>{' '}
            <span className="muted">added by {f.by}</span>
          </li>
        ))}
      </ul>
      {error && <p role="alert">{error}</p>}
      {canAdd && files.data.length < 5 && (
        <Field label={`Add a file to ${what}`} hint="PDF, PNG or JPEG, up to 5 MB">
          {(p) => (
            <input
              {...p}
              type="file"
              accept="application/pdf,image/png,image/jpeg"
              onChange={(ev) => {
                const file = ev.target.files?.[0];
                ev.target.value = '';
                if (file) void add(file);
              }}
            />
          )}
        </Field>
      )}
    </div>
  );
}
