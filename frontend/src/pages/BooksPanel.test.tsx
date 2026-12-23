import { screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it } from 'vitest';
import { axeViolations, renderWithApp, stubFetch } from '../test/render';
import { BooksPanel, parseStatement } from './BooksPanel';

describe('parseStatement', () => {
  it('reads rows, money out, quoted commas, and reports the rows it cannot read', () => {
    const r = parseStatement(
      'Date,Description,Amount,Reference\n2026-11-21,NEFT chairs,-7777.00,NEFT-1\n2026-11-22,"Fees, Grade 5",1234.5\nnot a row\n2026-11-23,Zero,0',
    );
    expect(r.lines).toEqual([
      { onDate: '2026-11-21', description: 'NEFT chairs', amountPaise: -777700, reference: 'NEFT-1' },
      { onDate: '2026-11-22', description: 'Fees, Grade 5', amountPaise: 123450 },
    ]);
    expect(r.bad).toEqual([4, 5]);
  });
});

describe('BooksPanel', () => {
  it('shows the ledger and matches a bank line to a suggested record', async () => {
    const calls = stubFetch((url, init) => {
      if (url.includes('/ledger?'))
        return {
          body: {
            from: '2026-11-01',
            to: '2026-11-30',
            entries: [
              {
                kind: 'VENDOR_PAYMENT',
                id: 'v1',
                on: '2026-11-20',
                account: 'Purchases: IT Lab',
                direction: 'OUT',
                amountPaise: 777700,
                reference: 'NEFT-1',
                text: 'Chairs',
                matched: false,
              },
            ],
            accounts: [{ account: 'Purchases: IT Lab', inPaise: 0, outPaise: 777700 }],
            inPaise: 0,
            outPaise: 777700,
            netPaise: -777700,
          },
        };
      if (url.includes('/finance/consolidated'))
        return { body: { from: 'a', to: 'b', campuses: [], inPaise: 0, outPaise: 0, netPaise: 0 } };
      if (url.includes('/bank-reconciliation'))
        return {
          body: {
            from: 'a',
            to: 'b',
            unmatchedLines: 1,
            unmatchedEntries: 1,
            unmatchedLinesPaise: -777700,
            lines: [
              {
                id: 'l1',
                onDate: '2026-11-21',
                description: 'NEFT chairs',
                amountPaise: -777700,
                reference: 'NEFT-1',
                matchedKind: null,
                matchedId: null,
                matchedText: null,
                suggestions: [{ kind: 'VENDOR_PAYMENT', id: 'v1', on: '2026-11-20', text: 'Chairs' }],
              },
            ],
          },
        };
      if (url.endsWith('/match') && init.method === 'POST') return { body: { matched: true } };
      return { status: 404, body: { code: 'not_found', detail: 'no' } };
    });
    const { container } = renderWithApp(<BooksPanel campusId="c" />);
    expect(await screen.findByText('Purchases: IT Lab', { selector: 'th' })).toBeInTheDocument();
    expect(await axeViolations(container)).toEqual([]);
    await userEvent.click(await screen.findByRole('button', { name: 'Match NEFT chairs to Chairs' }));
    const m = calls.find((c) => c.url.endsWith('/bank-lines/l1/match'))!;
    expect(JSON.parse(String(m.init.body))).toEqual({ kind: 'VENDOR_PAYMENT', id: 'v1' });
  });
});
