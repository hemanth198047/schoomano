export type ImportedMark = { kind: 'SCORED'; marks: string } | { kind: 'ABSENT' } | { kind: 'EXEMPT' };

export interface MarksImport {
  /** Marks keyed by the child's school reference. */
  marks: Record<string, ImportedMark>;
  /** One plain sentence for each row that could not be used. */
  problems: string[];
}

/**
 * Reads pasted marks, one child per line: a school reference then a number, A (absent) or E (exempt), separated by a comma, tab
 * or semicolon (a spreadsheet paste works). A first line that is a heading is skipped.
 */
export function readMarks(text: string, maxMarks: number, knownRefs: Set<string>): MarksImport {
  const marks: Record<string, ImportedMark> = {};
  const problems: string[] = [];
  const lines = text.split(/\r?\n/).filter((l) => l.trim() !== '');
  lines.forEach((line, index) => {
    const cells = line.split(/[,\t;]/).map((c) => c.trim());
    const ref = cells[0] ?? '';
    const value = cells[1] ?? '';
    const n = index + 1;
    if (
      index === 0 &&
      !knownRefs.has(ref) &&
      Number.isNaN(Number(value)) &&
      !/^(a|ab|absent|e|ex|exempt)$/i.test(value)
    )
      return;
    if (!knownRefs.has(ref)) {
      problems.push(`Line ${n}: ${ref || 'no reference'} is not in this class.`);
      return;
    }
    if (ref in marks) {
      problems.push(`Line ${n}: ${ref} appears twice.`);
      return;
    }
    if (/^(a|ab|absent)$/i.test(value)) {
      marks[ref] = { kind: 'ABSENT' };
    } else if (/^(e|ex|exempt)$/i.test(value)) {
      marks[ref] = { kind: 'EXEMPT' };
    } else if (value !== '' && !Number.isNaN(Number(value))) {
      const x = Number(value);
      if (x < 0 || x > maxMarks) {
        problems.push(`Line ${n}: ${value} is not between 0 and ${maxMarks}.`);
        return;
      }
      marks[ref] = { kind: 'SCORED', marks: String(x) };
    } else {
      problems.push(`Line ${n}: "${value}" is not a number, A (absent) or E (exempt).`);
    }
  });
  return { marks, problems };
}
