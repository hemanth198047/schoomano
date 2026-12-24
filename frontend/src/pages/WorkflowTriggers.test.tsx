import { screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it } from 'vitest';
import type { WorkflowChain } from '../api/types';
import { axeViolations, renderWithApp, stubFetch } from '../test/render';
import { WorkflowTriggers } from './WorkflowTriggers';

const chain: WorkflowChain = {
  id: 'k1',
  chainKey: 'overdue-review',
  version: 1,
  name: 'Overdue review',
  status: 'PUBLISHED',
  steps: [],
};

describe('WorkflowTriggers', () => {
  it('adds and stops an automatic request', async () => {
    const calls = stubFetch((_url, init) =>
      init?.method === 'POST'
        ? { body: {} }
        : {
            body: [
              {
                id: 't1',
                event: 'INVOICE_OVERDUE',
                chainKey: 'overdue-review',
                afterDays: 30,
                status: 'ACTIVE',
                createdAt: '2026-12-01T00:00:00Z',
              },
            ],
          },
    );
    const { container } = renderWithApp(<WorkflowTriggers campusId="c1" chains={[chain]} />);
    expect(await screen.findByText(/an invoice is overdue by 30 days/)).toBeInTheDocument();
    expect(await axeViolations(container)).toEqual([]);
    await userEvent.clear(screen.getByLabelText('by at least (days)'));
    await userEvent.type(screen.getByLabelText('by at least (days)'), '7');
    await userEvent.click(screen.getByRole('button', { name: 'Add automatic request' }));
    const add = calls.find((c) => c.init.method === 'POST' && c.url.endsWith('/workflow-triggers'))!;
    expect(JSON.parse(String(add.init.body))).toEqual({
      event: 'COMPLIANCE_OVERDUE',
      chainKey: 'overdue-review',
      afterDays: 7,
    });
    await userEvent.click(screen.getByRole('button', { name: /^Stop asking Overdue review/ }));
    expect(calls.some((c) => c.url.endsWith('/workflow-triggers/t1/retire'))).toBe(true);
  });
});
