import type { HomeworkItem, HomeworkProgress } from './types';

/** One readable line per task, with the due date in words relative to today (all dates are YYYY-MM-DD). */
export function homeworkLine(item: HomeworkItem, today: string): string {
  const days = Math.round((Date.parse(item.dueOn) - Date.parse(today)) / 86_400_000);
  const when =
    days < -1
      ? `${-days} days ago`
      : days === -1
        ? 'yesterday'
        : days === 0
          ? 'today'
          : days === 1
            ? 'tomorrow'
            : `in ${days} days`;
  return `${item.subjectName}: ${item.title}, due ${when}`;
}

const STATUS_WORDS: Record<NonNullable<HomeworkProgress['status']>, string> = {
  SUBMITTED: 'Handed in',
  LATE: 'Handed in late',
  EXCUSED: 'Excused',
  MISSING: 'Not handed in',
};

/** What the teacher recorded, in words, or null when nothing has been recorded yet. */
export function progressLine(p: HomeworkProgress | undefined): string | null {
  if (!p?.status) return null;
  return p.feedback ? `${STATUS_WORDS[p.status]}. ${p.feedback}` : STATUS_WORDS[p.status];
}
