import { useState } from 'react';
import { ApiError, apiRequest } from '../api/client';
import { useApiSession } from '../app/session';
import { useApiResource } from '../app/useApiResource';
import { Button } from '../components/Button';

interface Storage {
  backend: 'DATABASE' | 'FILESYSTEM';
  filesystemAvailable: boolean;
  databaseFiles: number;
  filesystemFiles: number;
}

/** B205: where the school keeps new attached files. Files already kept stay where they are. Shown to those who may read it. */
export function FileStoragePanel() {
  const session = useApiSession();
  const [s, reload] = useApiResource<Storage>('/api/v1/files/storage');
  const [error, setError] = useState<string | null>(null);
  if (s.status !== 'ready' || typeof s.data.backend !== 'string') return null;
  async function choose(backend: Storage['backend']) {
    setError(null);
    try {
      await apiRequest(session, '/api/v1/files/storage', { method: 'PUT', body: { backend } });
      reload();
    } catch (e) {
      setError(e instanceof ApiError ? e.detail : 'Something went wrong. Try again.');
    }
  }
  const other = s.data.backend === 'DATABASE' ? 'FILESYSTEM' : 'DATABASE';
  return (
    <section aria-labelledby="storage-h">
      <h2 id="storage-h">Where files are kept</h2>
      <p>
        New files are kept{' '}
        {s.data.backend === 'DATABASE' ? 'in the school database' : 'on the school file volume'}.{' '}
        {s.data.databaseFiles} files are in the database and {s.data.filesystemFiles} on the volume. Changing
        this does not move files already kept.
      </p>
      {(other === 'DATABASE' || s.data.filesystemAvailable) && (
        <Button variant="secondary" onClick={() => void choose(other)}>
          {other === 'DATABASE' ? 'Keep new files in the database' : 'Keep new files on the file volume'}
        </Button>
      )}
      {other === 'FILESYSTEM' && !s.data.filesystemAvailable && (
        <p className="muted">
          A file volume has not been set up for this service. Ask the operator if you want one.
        </p>
      )}
      {error && <p role="alert">{error}</p>}
    </section>
  );
}
