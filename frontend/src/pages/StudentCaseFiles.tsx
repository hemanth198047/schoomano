import { useState } from 'react';
import { ApiError, apiBlob, apiRequest } from '../api/client';
import type { SupportCaseFile } from '../api/types';
import { useApiSession } from '../app/session';
import { Button } from '../components/Button';
import { Field } from '../components/Field';

const message = (e: unknown) => (e instanceof ApiError ? e.detail : 'Something went wrong. Try again.');

/** Reports, letters and scans kept with a case. They are permanent: they can be added and downloaded, never removed. */
export function CaseFiles({
  caseId,
  files,
  closed,
  onChanged,
}: {
  caseId: string;
  files: SupportCaseFile[];
  closed: boolean;
  onChanged: () => void;
}) {
  const session = useApiSession();
  const [error, setError] = useState<string | null>(null);

  async function attach(file: File) {
    setError(null);
    try {
      const form = new FormData();
      form.append('file', file);
      await apiRequest(session, `/api/v1/support-cases/${caseId}/files`, { method: 'POST', form });
      onChanged();
    } catch (e) {
      setError(message(e));
    }
  }

  async function download(f: SupportCaseFile) {
    setError(null);
    try {
      const blob = await apiBlob(session, `/api/v1/support-cases/${caseId}/files/${f.id}`);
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

  return (
    <>
      <h3>Files</h3>
      {files.length === 0 ? (
        <p className="muted">No files kept with this case.</p>
      ) : (
        <ul className="plain-list" aria-label="Case files">
          {files.map((f) => (
            <li key={f.id}>
              <Button variant="quiet" onClick={() => void download(f)}>{`Download ${f.fileName}`}</Button>{' '}
              <span className="muted">
                {f.by}, {f.at.slice(0, 10)}
              </span>
            </li>
          ))}
        </ul>
      )}
      {error && <p role="alert">{error}</p>}
      {!closed && files.length < 10 && (
        <Field
          label="Keep a file with this case"
          hint="PDF, PNG or JPEG, up to 5 MB. It cannot be removed later."
        >
          {(p) => (
            <input
              {...p}
              type="file"
              accept="application/pdf,image/png,image/jpeg"
              onChange={(ev) => {
                const file = ev.target.files?.[0];
                ev.target.value = '';
                if (file) void attach(file);
              }}
            />
          )}
        </Field>
      )}
    </>
  );
}
