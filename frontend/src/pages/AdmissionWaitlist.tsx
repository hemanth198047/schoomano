import { useState } from 'react';
import { ApiError, apiRequest } from '../api/client';
import type { AdmissionItem } from '../api/types';
import { useApiSession } from '../app/session';
import { Button } from '../components/Button';
import { Field } from '../components/Field';
import { StatusBadge } from '../components/StatusBadge';

const PRIORITY = {
  NORMAL: 'Normal',
  SIBLING: 'Sibling at the school',
  STAFF_WARD: "Staff member's child",
} as const;
const message = (e: unknown) => (e instanceof ApiError ? e.detail : 'Something went wrong. Try again.');

/** B169: priority (sibling, staff ward) and waitlist place of an application. */
export function WaitlistControls({
  item,
  canManage,
  onChanged,
}: {
  item: AdmissionItem;
  canManage: boolean;
  onChanged: () => void;
}) {
  const session = useApiSession();
  const [priority, setPriority] = useState<keyof typeof PRIORITY>(item.priority ?? 'NORMAL');
  const [note, setNote] = useState(item.priorityNote ?? '');
  const [error, setError] = useState<string | null>(null);
  const live = ['ENQUIRY', 'APPLIED', 'OFFERED', 'ACCEPTED'].includes(item.status);
  const normal = (item.priority ?? 'NORMAL') === 'NORMAL';

  async function act(path: string, init: { method: string; body?: unknown }) {
    setError(null);
    try {
      await apiRequest(session, path, init);
      onChanged();
    } catch (e) {
      setError(message(e));
    }
  }
  if (!live) return null;
  return (
    <div>
      {!normal && (
        <p>
          <StatusBadge tone="info">{PRIORITY[item.priority ?? 'NORMAL']}</StatusBadge>{' '}
          <span className="muted">{item.priorityNote}</span>
        </p>
      )}
      {item.waitlistedAt && (
        <p>
          <StatusBadge tone="warning">On the waitlist</StatusBadge>
        </p>
      )}
      {error && <p role="alert">{error}</p>}
      {canManage && (
        <div
          className="form form--inline"
          role="group"
          aria-label={`Priority and waitlist for ${item.childName}`}
        >
          <Field label="Priority">
            {(p) => (
              <select
                {...p}
                value={priority}
                onChange={(e) => setPriority(e.target.value as keyof typeof PRIORITY)}
              >
                {Object.entries(PRIORITY).map(([k, v]) => (
                  <option key={k} value={k}>
                    {v}
                  </option>
                ))}
              </select>
            )}
          </Field>
          {priority !== 'NORMAL' && (
            <Field label="Why" hint="At least 5 characters">
              {(p) => <input {...p} value={note} maxLength={300} onChange={(e) => setNote(e.target.value)} />}
            </Field>
          )}
          <Button
            variant="quiet"
            disabled={priority !== 'NORMAL' && note.trim().length < 5}
            onClick={() =>
              void act(`/api/v1/admissions/${item.id}/priority`, {
                method: 'PUT',
                body: { priority, note: priority === 'NORMAL' ? undefined : note.trim() },
              })
            }
          >
            Save priority
          </Button>
          {item.status === 'APPLIED' &&
            (item.waitlistedAt ? (
              <Button
                variant="quiet"
                onClick={() => void act(`/api/v1/admissions/${item.id}/waitlist/leave`, { method: 'POST' })}
              >
                Take off the waitlist
              </Button>
            ) : (
              <Button
                variant="quiet"
                onClick={() => void act(`/api/v1/admissions/${item.id}/waitlist`, { method: 'POST' })}
              >
                Put on the waitlist
              </Button>
            ))}
        </div>
      )}
    </div>
  );
}
