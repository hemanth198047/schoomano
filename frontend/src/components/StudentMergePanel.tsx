import { useState } from 'react';
import { ApiError, apiRequest } from '../api/client';
import type { StudentListItem } from '../api/types';
import { useApiSession } from '../app/session';
import { Button } from './Button';
import { Field } from './Field';
import { StudentFinder } from './StudentFinder';

/** For a child entered twice: this record is marked as a duplicate of the one kept. Guardian links move; history stays; it cannot be undone. */
export function StudentMergePanel({
  studentId,
  studentName,
  yearId,
}: {
  studentId: string;
  studentName: string;
  yearId: string;
}) {
  const session = useApiSession();
  const [keep, setKeep] = useState<StudentListItem | null>(null);
  const [reason, setReason] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [done, setDone] = useState<string | null>(null);

  async function merge() {
    if (!keep) return;
    setError(null);
    try {
      const r = await apiRequest<{ linksMoved: number; linksEnded: number }>(
        session,
        `/api/v1/students/${studentId}/merge`,
        {
          method: 'POST',
          body: { keepId: keep.id, reason: reason.trim() },
        },
      );
      setDone(
        `Merged into ${keep.displayName}. ${r.linksMoved} guardian link(s) moved, ${r.linksEnded} already there.`,
      );
    } catch (e) {
      setError(e instanceof ApiError ? e.detail : 'Something went wrong. Try again.');
    }
  }
  return (
    <section className="section" aria-labelledby="merge-h">
      <h2 id="merge-h" className="section__title">
        Entered twice?
      </h2>
      {done ? (
        <p role="status">{done}</p>
      ) : (
        <>
          <p>{`Merge ${studentName} into the record you want to keep. Their history stays on this record and the guardians are linked to the kept one. This cannot be undone.`}</p>
          {!keep ? (
            <StudentFinder
              yearId={yearId}
              label="Find the record to keep"
              actionLabel={(n) => `Keep ${n}`}
              onPick={async (s) => {
                setKeep(s);
                return true;
              }}
            />
          ) : (
            <>
              <p>
                Keeping <strong>{keep.displayName}</strong> ({keep.schoolRef}).{' '}
                <Button variant="quiet" onClick={() => setKeep(null)}>
                  Choose another
                </Button>
              </p>
              <div className="form">
                <Field label="Why are these the same child">
                  {(p) => (
                    <input
                      {...p}
                      value={reason}
                      maxLength={300}
                      onChange={(e) => setReason(e.target.value)}
                    />
                  )}
                </Field>
              </div>
              {error && (
                <p className="notice" role="alert">
                  {error}
                </p>
              )}
              <p className="form__actions">
                <Button variant="primary" disabled={reason.trim().length < 5} onClick={() => void merge()}>
                  Merge into this record
                </Button>
              </p>
            </>
          )}
        </>
      )}
    </section>
  );
}
