import type { TripReport } from '../api/types';
import { useApiResource } from '../app/useApiResource';
import { Button } from '../components/Button';
import { formatDay, formatPaise } from '../lib/format';
import { csvCell } from './InsightsExtras';

export function tripReportCsv(r: TripReport): string {
  const rows: (string | number | null)[][] = [
    [
      'Trip',
      'Destination',
      'Date',
      'Status',
      'Cost (paise)',
      'Invited',
      'Said yes',
      'Said no',
      'No answer',
      'Left',
      'Back',
      'Not back',
      'Consent %',
    ],
    ...r.trips.map((t) => [
      t.name,
      t.destination,
      t.tripDate,
      t.status,
      t.costPaise,
      t.invited,
      t.given,
      t.declined,
      t.noAnswer,
      t.departed,
      t.returned,
      t.notReturned,
      t.consentPercent,
    ]),
  ];
  return rows.map((x) => x.map(csvCell).join(',')).join('\r\n');
}

/** M19: the year's trips on one table, with a download for the office. */
export function TripReportPanel({ yearId }: { yearId: string }) {
  const [state] = useApiResource<TripReport>(`/api/v1/academic-years/${yearId}/trips/report`);
  if (state.status !== 'ready' || state.data.trips.length === 0) return null;
  const r = state.data;
  function save() {
    const url = URL.createObjectURL(new Blob([tripReportCsv(r)], { type: 'text/csv' }));
    const link = document.createElement('a');
    link.href = url;
    link.download = 'trip-report.csv';
    link.click();
    URL.revokeObjectURL(url);
  }
  return (
    <section aria-labelledby="trip-report-h">
      <h2 id="trip-report-h">Trip report</h2>
      <p className="muted">
        {r.totals.trips} trips, {r.totals.invited} places, {r.totals.given} said yes, {r.totals.declined} said
        no, {r.totals.noAnswer} not answered, {r.totals.notReturned} not yet back.
      </p>
      <table>
        <caption className="sr-only">Trips this year</caption>
        <thead>
          <tr>
            <th scope="col">Trip</th>
            <th scope="col">Date</th>
            <th scope="col">Cost</th>
            <th scope="col">Yes</th>
            <th scope="col">No</th>
            <th scope="col">No answer</th>
            <th scope="col">Back</th>
            <th scope="col">Consent</th>
          </tr>
        </thead>
        <tbody>
          {r.trips.map((t) => (
            <tr key={t.tripId}>
              <th scope="row">{t.name}</th>
              <td>{formatDay(t.tripDate)}</td>
              <td>{formatPaise(t.costPaise)}</td>
              <td>{t.given}</td>
              <td>{t.declined}</td>
              <td>{t.noAnswer}</td>
              <td>
                {t.returned} of {t.departed}
              </td>
              <td>{t.consentPercent === null ? 'none invited' : `${t.consentPercent}%`}</td>
            </tr>
          ))}
        </tbody>
      </table>
      <p className="no-print">
        <Button variant="secondary" onClick={save}>
          Download the trip report
        </Button>
      </p>
    </section>
  );
}
