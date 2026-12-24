import type { HealthSummary } from '../api/types';
import { useApiResource } from '../app/useApiResource';

/** Read-only. Shown only when the school has switched it on and the link is a full one; otherwise the server answers "not found" and nothing appears. */
export function GuardianHealthSummary({ studentId, childName }: { studentId: string; childName: string }) {
  const [summary] = useApiResource<HealthSummary>(`/api/v1/students/${studentId}/health-summary`);
  if (summary.status !== 'ready') {
    return null;
  }
  const s = summary.data;
  const rows: [string, string | null][] = [
    ['Blood group', s.bloodGroup],
    ['Allergies', s.allergies],
    ['Conditions', s.conditions],
    ['Medicines', s.medicines],
    ['Emergency note', s.emergencyFlag],
  ];
  return (
    <div>
      <p className="child__caps-label">{`Health information the school holds for ${childName}`}</p>
      <dl>
        {rows.map(([label, value]) => (
          <div key={label}>
            <dt>{label}</dt>
            <dd>{value ?? 'Not recorded'}</dd>
          </div>
        ))}
      </dl>
      <p>To change anything here, tell the school nurse.</p>
    </div>
  );
}
