import type { Client } from './api';
import { formatPaise } from './money';

export interface CampusFigures {
  campusName: string;
  yearLabel: string;
  enrolled: number;
  attendancePercent: number | null;
  marks: number;
  lowestClasses: { section: string; percent: number }[];
  overdueInvoices: number;
  overduePaise: number;
  outstandingPaise: number;
}

interface Overview {
  yearLabel: string;
  enrolment: { enrolled: number };
  attendance: {
    marks: number;
    percent: number | null;
    sections: { section: string; percent: number | null }[];
  };
  fees: { overdueInvoices: number; overduePaise: number; outstandingPaise: number };
}

const isoDay = (d: Date) => d.toISOString().slice(0, 10);

/** The last seven days in India, ending today. */
export function lastWeek(now: Date = new Date()): { from: string; to: string } {
  const ist = new Date(now.getTime() + 5.5 * 3600 * 1000);
  return { from: isoDay(new Date(ist.getTime() - 6 * 86400000)), to: isoDay(ist) };
}

/** Figures for each campus that has a current year and lets this person see them; others are left out. */
export async function loadFigures(
  client: Pick<Client, 'request'>,
  campuses: { id: string; name: string }[],
  now: Date = new Date(),
): Promise<CampusFigures[]> {
  const { from, to } = lastWeek(now);
  const out = await Promise.all(
    campuses.map(async (c): Promise<CampusFigures | null> => {
      try {
        const s = await client.request<{ year: { id: string } | null }>(
          `/api/v1/campuses/${c.id}/academic-structure`,
        );
        if (!s.year) return null;
        const o = await client.request<Overview>(
          `/api/v1/academic-years/${s.year.id}/analytics?from=${from}&to=${to}`,
        );
        return {
          campusName: c.name,
          yearLabel: o.yearLabel,
          enrolled: o.enrolment.enrolled,
          attendancePercent: o.attendance.percent,
          marks: o.attendance.marks,
          lowestClasses: o.attendance.sections
            .filter((x): x is { section: string; percent: number } => x.percent !== null)
            .slice(0, 3),
          overdueInvoices: o.fees.overdueInvoices,
          overduePaise: o.fees.overduePaise,
          outstandingPaise: o.fees.outstandingPaise,
        };
      } catch {
        return null;
      }
    }),
  );
  return out.filter((x): x is CampusFigures => x !== null);
}

export const percentText = (p: number | null): string => (p === null ? 'no data' : `${p.toFixed(1)}%`);

export function feeLine(f: CampusFigures): string {
  if (f.overdueInvoices === 0) return `No overdue fees. ${formatPaise(f.outstandingPaise)} outstanding.`;
  return `${f.overdueInvoices} overdue ${f.overdueInvoices === 1 ? 'invoice' : 'invoices'}, ${formatPaise(f.overduePaise)}. ${formatPaise(f.outstandingPaise)} outstanding in all.`;
}
