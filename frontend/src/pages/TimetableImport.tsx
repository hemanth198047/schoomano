import { useState } from 'react';
import { ApiError, apiRequest } from '../api/client';
import { useApiSession } from '../app/session';
import { Button } from '../components/Button';
import { Field } from '../components/Field';
import { StatusBadge } from '../components/StatusBadge';

interface PreviewRow {
  line: number;
  status: 'NEW' | 'SAME' | 'PROBLEM';
  message: string | null;
  classLabel: string;
  day: string;
  period: string;
  subject: string;
  teacher: string;
  room: string;
}

interface Preview {
  toAdd: number;
  unchanged: number;
  problems: number;
  fileProblem: string | null;
  canImport: boolean;
  rows: PreviewRow[];
}

const EXAMPLE =
  'class,day,period,subject,teacher,room\nCBSE-K12 Grade 6 A,Monday,1,Mathematics,Ravi Kumar,R101';

/**
 * Bulk timetable upload: paste or choose a CSV, check it (nothing is saved), then import. The server saves the whole
 * file or none of it, and says which line to fix.
 */
export function TimetableImport({ yearId, onImported }: { yearId: string; onImported: () => void }) {
  const session = useApiSession();
  const [csv, setCsv] = useState('');
  const [preview, setPreview] = useState<Preview | null>(null);
  const [problems, setProblems] = useState<string[]>([]);
  const [done, setDone] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  function edit(text: string) {
    setCsv(text);
    setPreview(null);
    setProblems([]);
    setDone(null);
  }

  async function check() {
    setBusy(true);
    setProblems([]);
    setDone(null);
    try {
      setPreview(
        await apiRequest<Preview>(session, `/api/v1/academic-years/${yearId}/timetable/import/preview`, {
          method: 'POST',
          body: { csv },
        }),
      );
    } catch (e) {
      setPreview(null);
      setProblems([e instanceof ApiError ? e.detail : 'Something went wrong.']);
    } finally {
      setBusy(false);
    }
  }

  async function save() {
    setBusy(true);
    setProblems([]);
    try {
      const result = await apiRequest<{ added: number; unchanged: number }>(
        session,
        `/api/v1/academic-years/${yearId}/timetable/import`,
        { method: 'POST', body: { csv } },
      );
      setDone(
        `Imported ${result.added} ${result.added === 1 ? 'lesson' : 'lessons'}` +
          (result.unchanged > 0 ? `; ${result.unchanged} were already there.` : '.'),
      );
      setCsv('');
      setPreview(null);
      onImported();
    } catch (e) {
      const err = e instanceof ApiError ? e : null;
      setProblems(err && err.problems.length > 0 ? err.problems : [err?.detail ?? 'Something went wrong.']);
    } finally {
      setBusy(false);
    }
  }

  return (
    <section aria-labelledby="ttimport-h">
      <h2 id="ttimport-h">Import lessons from a file</h2>
      <p className="muted">
        One lesson per row, with the columns class, day, period, subject, teacher and, if you use it, room.
        Check the file first; nothing is saved until you import. Lessons already in the timetable are skipped,
        and a file with a mistake saves nothing.
      </p>
      <pre className="muted">{EXAMPLE}</pre>
      <Field label="Choose a CSV file">
        {(p) => (
          <input
            {...p}
            type="file"
            accept=".csv,text/csv"
            onChange={(e) => {
              const file = e.target.files?.[0];
              if (file) void file.text().then(edit);
            }}
          />
        )}
      </Field>
      <Field label="Or paste the lessons here">
        {(p) => <textarea {...p} rows={6} value={csv} onChange={(e) => edit(e.target.value)} />}
      </Field>
      <Button variant="secondary" busy={busy} disabled={csv.trim() === ''} onClick={() => void check()}>
        Check the file
      </Button>

      {done && <p role="status">{done}</p>}
      {problems.length > 0 && (
        <ul role="alert">
          {problems.map((p) => (
            <li key={p}>{p}</li>
          ))}
        </ul>
      )}

      {preview?.fileProblem && <p role="alert">{preview.fileProblem}</p>}
      {preview && !preview.fileProblem && (
        <>
          <p role="status">
            {preview.toAdd} to add, {preview.unchanged} already there, {preview.problems} to fix.
          </p>
          <div className="table-wrap">
            <table>
              <caption className="visually-hidden">Lessons in the file</caption>
              <thead>
                <tr>
                  <th scope="col">Line</th>
                  <th scope="col">Class</th>
                  <th scope="col">Day</th>
                  <th scope="col">Period</th>
                  <th scope="col">Subject</th>
                  <th scope="col">Teacher</th>
                  <th scope="col">Result</th>
                </tr>
              </thead>
              <tbody>
                {preview.rows.map((r) => (
                  <tr key={r.line}>
                    <td>{r.line}</td>
                    <td>{r.classLabel}</td>
                    <td>{r.day}</td>
                    <td>{r.period}</td>
                    <td>{r.subject}</td>
                    <td>{r.teacher}</td>
                    <td>
                      {r.status === 'PROBLEM' ? (
                        <StatusBadge tone="danger">{r.message ?? 'Needs fixing'}</StatusBadge>
                      ) : r.status === 'SAME' ? (
                        <StatusBadge tone="neutral">Already there</StatusBadge>
                      ) : (
                        <StatusBadge tone="success">New</StatusBadge>
                      )}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
          <Button variant="primary" busy={busy} disabled={!preview.canImport} onClick={() => void save()}>
            {`Import ${preview.toAdd} ${preview.toAdd === 1 ? 'lesson' : 'lessons'}`}
          </Button>
        </>
      )}
    </section>
  );
}
