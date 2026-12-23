import { useState } from 'react';
import { ApiError } from '../api/client';
import { apiRequest } from '../api/client';
import type { AchievementCertificate } from '../api/types';
import { useApiSession } from '../app/session';
import { Button } from '../components/Button';
import { formatDay } from '../lib/format';

/** M18: opens the certificate for one achievement so it can be printed. Voided achievements have none. */
export function CertificateButton({ achievementId, label }: { achievementId: string; label: string }) {
  const session = useApiSession();
  const [cert, setCert] = useState<AchievementCertificate | null>(null);
  const [problem, setProblem] = useState<string | null>(null);

  async function open() {
    setProblem(null);
    try {
      setCert(
        await apiRequest<AchievementCertificate>(
          session,
          `/api/v1/activity-achievements/${achievementId}/certificate`,
        ),
      );
    } catch (e) {
      setProblem(e instanceof ApiError ? e.detail : 'Something went wrong. Try again.');
    }
  }

  return (
    <>
      <Button variant="quiet" onClick={() => void open()}>
        {`Certificate for ${label}`}
      </Button>
      {problem && <span role="alert"> {problem}</span>}
      {cert && (
        <article aria-label="Certificate" className="certificate">
          <h3>{cert.campusName}</h3>
          <p>This certifies that</p>
          <p>
            <strong>{cert.studentName}</strong>
          </p>
          <p>
            achieved <strong>{cert.title}</strong> at {cert.level.toLowerCase()} level in {cert.activityName}
            {cert.note ? `. ${cert.note}` : ''}.
          </p>
          <p>
            {formatDay(cert.achievedOn)}
            {cert.leadName ? `, led by ${cert.leadName}` : ''}. Serial {cert.serial}.
          </p>
          <p className="no-print">
            <Button onClick={() => window.print()}>Print the certificate</Button>{' '}
            <Button variant="quiet" onClick={() => setCert(null)}>
              Close the certificate
            </Button>
          </p>
        </article>
      )}
    </>
  );
}
