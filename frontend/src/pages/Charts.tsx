import { formatPaise } from '../lib/format';

/** A line of percentages over time as a simple chart. The figures are also in a table next to it, so this is a picture only. */
export function TrendChart({
  title,
  points,
}: {
  title: string;
  points: { label: string; value: number | null }[];
}) {
  const known = points.filter((p): p is { label: string; value: number } => p.value !== null);
  if (known.length < 2) return null;
  const w = 480;
  const h = 140;
  const pad = 28;
  const x = (i: number) => pad + (i * (w - pad * 2)) / (points.length - 1);
  const y = (v: number) => h - pad - (Math.max(0, Math.min(100, v)) * (h - pad * 2)) / 100;
  const path = points
    .map((p, i) =>
      p.value === null
        ? null
        : `${i === 0 || points[i - 1]?.value === null ? 'M' : 'L'}${x(i).toFixed(1)},${y(p.value).toFixed(1)}`,
    )
    .filter(Boolean)
    .join(' ');
  const low = Math.min(...known.map((p) => p.value));
  const high = Math.max(...known.map((p) => p.value));
  return (
    <figure>
      <svg
        viewBox={`0 0 ${w} ${h}`}
        role="img"
        aria-label={`${title}: from ${known[0]!.value.toFixed(1)}% to ${known[known.length - 1]!.value.toFixed(1)}%, lowest ${low.toFixed(1)}%, highest ${high.toFixed(1)}%`}
        style={{ width: '100%', maxWidth: w, height: 'auto' }}
      >
        {[0, 50, 100].map((g) => (
          <g key={g}>
            <line x1={pad} x2={w - pad} y1={y(g)} y2={y(g)} stroke="currentColor" strokeOpacity={0.15} />
            <text x={pad - 4} y={y(g) + 4} textAnchor="end" fontSize="10" fill="currentColor">
              {g}
            </text>
          </g>
        ))}
        <path d={path} fill="none" stroke="currentColor" strokeWidth={2} />
        {points.map((p, i) =>
          p.value === null ? null : (
            <circle key={p.label} cx={x(i)} cy={y(p.value)} r={2.5} fill="currentColor" />
          ),
        )}
        <text x={pad} y={h - 6} fontSize="10" fill="currentColor">
          {points[0]?.label}
        </text>
        <text x={w - pad} y={h - 6} textAnchor="end" fontSize="10" fill="currentColor">
          {points[points.length - 1]?.label}
        </text>
      </svg>
      <figcaption className="muted">{title}</figcaption>
    </figure>
  );
}

/** Billed, collected and outstanding as bars of the same scale. */
export function MoneyBars({ rows }: { rows: { label: string; paise: number }[] }) {
  const max = Math.max(1, ...rows.map((r) => r.paise));
  return (
    <figure>
      <svg
        viewBox="0 0 480 90"
        role="img"
        aria-label={rows.map((r) => `${r.label} ${formatPaise(r.paise)}`).join(', ')}
        style={{ width: '100%', maxWidth: 480, height: 'auto' }}
      >
        {rows.map((r, i) => (
          <g key={r.label}>
            <text x={0} y={i * 28 + 16} fontSize="11" fill="currentColor">
              {r.label}
            </text>
            <rect
              x={90}
              y={i * 28 + 4}
              width={(380 * r.paise) / max}
              height={16}
              fill="currentColor"
              fillOpacity={0.7}
            />
          </g>
        ))}
      </svg>
    </figure>
  );
}
