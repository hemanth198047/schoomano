import { useApiResource } from '../app/useApiResource';
import { ErrorState, LoadingState } from '../components/States';
import { formatDateTime } from '../lib/format';

interface Answer {
  studentId: string;
  name: string;
  decision: 'GIVEN' | 'DECLINED';
  note: string | null;
  decidedAt: string;
  member: boolean;
}

/** What guardians have answered for an activity that asks for their consent. */
export function ActivityConsents({ activityId }: { activityId: string }) {
  const [answers, reload] = useApiResource<Answer[]>(`/api/v1/activities/${activityId}/consents`);
  return (
    <section aria-label="Parent consent">
      <h3>Parent consent</h3>
      {answers.status === 'loading' && <LoadingState label="Loading consent answers" />}
      {answers.status === 'error' && <ErrorState error={answers.error} onRetry={reload} />}
      {answers.status === 'ready' &&
        (answers.data.length === 0 ? (
          <p className="muted">No guardian has answered yet. Children can join once a guardian says yes.</p>
        ) : (
          <ul className="plain-list">
            {answers.data.map((a) => (
              <li key={a.studentId}>
                <strong>{a.name}</strong>: {a.decision === 'GIVEN' ? 'consent given' : 'consent declined'}
                {a.member ? ', in the activity' : ''}{' '}
                <span className="muted">({formatDateTime(a.decidedAt)})</span>
                {a.note ? <span className="muted"> {a.note}</span> : null}
              </li>
            ))}
          </ul>
        ))}
    </section>
  );
}
