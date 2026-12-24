import { useState } from 'react';
import type { StudentListItem } from '../api/types';
import { useApiResource } from '../app/useApiResource';
import { Button } from './Button';
import { Field } from './Field';

/** Searches the children of an academic year by name and offers one action per match. */
export function StudentFinder({
  yearId,
  label,
  actionLabel,
  onPick,
}: {
  yearId: string;
  label: string;
  actionLabel: (name: string) => string;
  onPick: (student: StudentListItem) => Promise<boolean>;
}) {
  const [query, setQuery] = useState('');
  const [submitted, setSubmitted] = useState('');
  const [found] = useApiResource<{ students: StudentListItem[] }>(
    submitted ? `/api/v1/academic-years/${yearId}/students?limit=8&q=${encodeURIComponent(submitted)}` : null,
  );
  return (
    <div>
      <div className="form form--inline">
        <Field label={label}>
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
                  void onPick(s).then((ok) => {
                    if (ok) {
                      setSubmitted('');
                      setQuery('');
                    }
                  });
                }}
              >
                {actionLabel(s.displayName)}
              </Button>
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}
