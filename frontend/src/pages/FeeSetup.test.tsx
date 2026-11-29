import { screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it } from 'vitest';
import { renderWithApp, stubFetch } from '../test/render';
import { FeeHeads, IssueToChild } from './FeeSetup';

const heads = [{ id: 'h1', code: 'TUITION', name: 'Tuition', status: 'ACTIVE' }];

describe('FeeSetup', () => {
  it('lists fee heads and adds one with a code in capitals', async () => {
    const calls = stubFetch((url, init) => {
      if (url.endsWith('/fee-heads') && init.method === 'POST') return { status: 201, body: heads[0] };
      if (url.endsWith('/fee-heads')) return { body: heads };
      return { status: 404, body: { code: 'not_found', detail: 'no' } };
    });
    renderWithApp(<FeeHeads campusId="n" />);
    expect(await screen.findByText('TUITION')).toBeInTheDocument();
    await userEvent.type(screen.getByLabelText(/Fee head code/), 'b');
    await userEvent.type(screen.getByLabelText(/Fee head name/), 'Bus');
    await userEvent.click(screen.getByRole('button', { name: 'Add fee head' }));
    expect(screen.getByRole('alert')).toHaveTextContent('Enter a code');
    await userEvent.type(screen.getByLabelText(/Fee head code/), 'us-1');
    await userEvent.click(screen.getByRole('button', { name: 'Add fee head' }));
    const post = calls.find((c) => c.init.method === 'POST')!;
    expect(JSON.parse(String(post.init.body))).toEqual({ code: 'BUS-1', name: 'Bus' });
  });

  it('finds a child, then issues one invoice for the amount in paise', async () => {
    const calls = stubFetch((url, init) => {
      if (url.endsWith('/fee-heads')) return { body: heads };
      if (url.includes('/students?')) {
        return {
          body: {
            total: 1,
            students: [
              {
                id: 'st1',
                schoolRef: 'S1',
                displayName: 'Anaya Rao',
                gradeName: 'Grade 5',
                sectionCode: 'A',
                guardians: 1,
                status: 'ENROLLED',
              },
            ],
          },
        };
      }
      if (url.endsWith('/invoices') && init.method === 'POST')
        return { status: 201, body: { number: 'INV-1' } };
      return { status: 404, body: { code: 'not_found', detail: 'no' } };
    });
    renderWithApp(<IssueToChild yearId="y1" campusId="n" />);
    expect(screen.getByRole('button', { name: 'Issue invoice' })).toBeDisabled();
    await userEvent.type(screen.getByLabelText(/Find a child/), 'Anaya');
    await userEvent.click(screen.getByRole('button', { name: 'Search' }));
    await userEvent.click(await screen.findByRole('button', { name: 'Choose Anaya Rao' }));
    await userEvent.selectOptions(await screen.findByLabelText(/Fee head/), 'h1');
    await userEvent.type(screen.getByLabelText(/Invoice amount/), '1500.50');
    await userEvent.type(screen.getByLabelText(/Invoice due date/), '2026-12-31');
    await userEvent.click(screen.getByRole('button', { name: 'Issue invoice' }));
    expect(await screen.findByText('Issued INV-1 to Anaya Rao.')).toBeInTheDocument();
    const post = calls.find((c) => c.init.method === 'POST')!;
    expect(JSON.parse(String(post.init.body))).toEqual({
      studentId: 'st1',
      dueOn: '2026-12-31',
      lines: [{ feeHeadId: 'h1', description: 'Tuition', amountPaise: 150050 }],
    });
  });
});
