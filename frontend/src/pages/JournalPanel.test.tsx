import { screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it } from 'vitest';
import { axeViolations, renderWithApp, stubFetch } from '../test/render';
import { JournalPanel } from './JournalPanel';

const accounts = [
  { id: 'a1', code: '1000', name: 'Bank', type: 'ASSET', active: true },
  { id: 'a2', code: '4500', name: 'Grants', type: 'INCOME', active: true },
];

describe('JournalPanel', () => {
  it('posts a balanced entry, refuses an unbalanced one and reverses a mistake', async () => {
    const calls = stubFetch((url, init) => {
      if (url.endsWith('/chart-of-accounts')) return { body: accounts };
      if (url.includes('/journal?'))
        return {
          body: [
            {
              id: 'e1',
              on: '2026-12-01',
              memo: 'Grant received',
              reverses: null,
              reversedBy: null,
              by: 'Asha',
              lines: [
                { accountId: 'a1', code: '1000', name: 'Bank', debitPaise: 10000, creditPaise: 0 },
                { accountId: 'a2', code: '4500', name: 'Grants', debitPaise: 0, creditPaise: 10000 },
              ],
            },
          ],
        };
      if (url.includes('/trial-balance?'))
        return {
          body: {
            from: 'a',
            to: 'b',
            rows: [{ code: '1000', name: 'Bank', type: 'ASSET', debitPaise: 10000, creditPaise: 0 }],
            debitPaise: 10000,
            creditPaise: 10000,
            balanced: true,
          },
        };
      if (init?.method === 'POST') return { status: 201, body: {} };
      return { body: {} };
    });
    const { container } = renderWithApp(<JournalPanel campusId="c" />);
    expect(await screen.findByText('Debits equal credits')).toBeInTheDocument();
    expect(await axeViolations(container)).toEqual([]);

    await userEvent.type(screen.getByLabelText('Entry memo'), 'Bank charges');
    await userEvent.type(screen.getByLabelText('Line 1 debit (rupees)'), '50');
    await userEvent.type(screen.getByLabelText('Line 2 credit (rupees)'), '40');
    await userEvent.click(screen.getByRole('button', { name: 'Post entry' }));
    expect(await screen.findByText('Debits and credits must be equal.')).toBeInTheDocument();
    expect(calls.some((c) => c.url.endsWith('/journal') && c.init.method === 'POST')).toBe(false);

    await userEvent.clear(screen.getByLabelText('Line 2 credit (rupees)'));
    await userEvent.type(screen.getByLabelText('Line 2 credit (rupees)'), '50');
    await userEvent.click(screen.getByRole('button', { name: 'Post entry' }));
    const post = calls.find((c) => c.url.endsWith('/journal') && c.init.method === 'POST')!;
    expect(JSON.parse(String(post.init.body)).lines).toEqual([
      { accountId: 'a1', debitPaise: 5000, creditPaise: 0 },
      { accountId: 'a1', debitPaise: 0, creditPaise: 5000 },
    ]);

    await userEvent.click(await screen.findByRole('button', { name: 'Reverse Grant received' }));
    expect(calls.some((c) => c.url.endsWith('/journal-entries/e1/reverse') && c.init.method === 'POST')).toBe(
      true,
    );
  });
});
