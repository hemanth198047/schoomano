import { useState } from 'react';
import type { ActivityParticipation, ActivityReportRow } from '../api/types';
import { useApiResource } from '../app/useApiResource';
import { Button } from '../components/Button';
import { EmptyState, ErrorState, LoadingState } from '../components/States';
import { StatusBadge } from '../components/StatusBadge';

/** B153: one line per activity (members, sessions, attendance, achievements) with a per-member breakdown. */
export function ActivityReport({ yearId }: { yearId: string }) {
  const [rows, reload] = useApiResource<ActivityReportRow[]>(
    `/api/v1/academic-years/${yearId}/activities/report`,
  );
  const [openId, setOpenId] = useState<string | null>(null);
  return (
    <section aria-labelledby="act-report-h">
      <h2 id="act-report-h">Participation report</h2>
      {rows.status === 'loading' && <LoadingState label="Loading the report" />}
      {rows.status === 'error' && <ErrorState error={rows.error} onRetry={reload} />}
      {rows.status === 'ready' &&
        (rows.data.length === 0 ? (
          <EmptyState title="Nothing to report yet" />
        ) : (
          <table>
            <caption className="sr-only">Participation by activity</caption>
            <thead>
              <tr>
                <th scope="col">Activity</th>
                <th scope="col">Members</th>
                <th scope="col">Waiting</th>
                <th scope="col">Sessions</th>
                <th scope="col">Attendance</th>
                <th scope="col">Achievements</th>
                <th scope="col">Needs a look</th>
              </tr>
            </thead>
            <tbody>
              {rows.data.map((r) => (
                <tr key={r.id}>
                  <th scope="row">
                    {r.name}
                    {r.status === 'CLOSED' ? ' (closed)' : ''}{' '}
                    <Button variant="quiet" onClick={() => setOpenId(openId === r.id ? null : r.id)}>
                      {openId === r.id ? `Hide members of ${r.name}` : `Members of ${r.name}`}
                    </Button>
                  </th>
                  <td>{r.members}</td>
                  <td>{r.waiting}</td>
                  <td>{r.sessions}</td>
                  <td>{r.attendancePercent === null ? 'No sessions marked' : `${r.attendancePercent}%`}</td>
                  <td>{r.achievements}</td>
                  <td>
                    {r.lowAttendance > 0 ? (
                      <StatusBadge tone="warning">{`${r.lowAttendance} below 60%`}</StatusBadge>
                    ) : (
                      '-'
                    )}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        ))}
      {openId && rows.status === 'ready' && <Members id={openId} />}
    </section>
  );
}

function Members({ id }: { id: string }) {
  const [list, reload] = useApiResource<ActivityParticipation[]>(`/api/v1/activities/${id}/participation`);
  return (
    <div>
      {list.status === 'loading' && <LoadingState label="Loading members" />}
      {list.status === 'error' && <ErrorState error={list.error} onRetry={reload} />}
      {list.status === 'ready' &&
        (list.data.length === 0 ? (
          <p className="muted">No members.</p>
        ) : (
          <ul className="plain-list" aria-label="Member attendance">
            {list.data.map((m) => (
              <li key={m.studentId}>
                {m.name}:{' '}
                {m.percent === null
                  ? 'no sessions yet'
                  : `${m.attended} of ${m.sessions} sessions (${m.percent}%)`}
              </li>
            ))}
          </ul>
        ))}
    </div>
  );
}
