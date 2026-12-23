import type { OperationsHealth } from '../api/types';
import { useApiResource } from '../app/useApiResource';
import { Button } from '../components/Button';
import { StatusBadge } from '../components/StatusBadge';

const WORDS = { OK: 'Fine', WATCH: 'Needs a look', ACTION: 'Stuck' } as const;

/** M30: whether the background work is keeping up. Counts only. */
export function OperationsHealthPanel() {
  const [state, reload] = useApiResource<OperationsHealth>('/api/v1/operations/health');
  if (state.status !== 'ready') return null;
  const h = state.data;
  return (
    <section aria-labelledby="ops-h">
      <h2 id="ops-h">Background work</h2>
      <p>
        Overall: <strong>{WORDS[h.overall]}</strong>
      </p>
      <ul className="plain-list">
        {h.signals.map((s) => (
          <li key={s.key}>
            {s.label}: <strong>{s.count}</strong>{' '}
            <StatusBadge tone={s.level === 'OK' ? 'success' : s.level === 'WATCH' ? 'warning' : 'danger'}>
              {WORDS[s.level]}
            </StatusBadge>
          </li>
        ))}
      </ul>
      <Button variant="quiet" onClick={reload}>
        Check again
      </Button>
    </section>
  );
}
