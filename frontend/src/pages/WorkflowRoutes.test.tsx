import { screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it } from 'vitest';
import type { WorkflowChain } from '../api/types';
import { renderWithApp, stubFetch } from '../test/render';
import { WorkflowRoutes } from './WorkflowRoutes';

const chain = (key: string, name: string): WorkflowChain => ({
  id: key,
  chainKey: key,
  version: 1,
  name,
  status: 'PUBLISHED',
  steps: [],
});

describe('WorkflowRoutes', () => {
  it('adds and retires a rule', async () => {
    const calls = stubFetch((_url, init) =>
      init?.method === 'POST'
        ? { body: {} }
        : {
            body: [
              {
                id: 'r1',
                fromChainKey: 'buy-small',
                toChainKey: 'buy-big',
                minAmountPaise: 5000000,
                requesterRoleKey: null,
                status: 'ACTIVE',
                createdAt: '2026-12-01T00:00:00Z',
              },
            ],
          },
    );
    renderWithApp(
      <WorkflowRoutes
        campusId="c1"
        chains={[chain('buy-small', 'Small spend'), chain('buy-big', 'Big spend')]}
      />,
    );
    expect(await screen.findByText(/or more goes to Big spend/)).toBeInTheDocument();
    await userEvent.type(screen.getByLabelText('and the amount reaches (rupees)'), '75000');
    await userEvent.type(screen.getByLabelText('only from people with the role (optional)'), 'Teacher');
    await userEvent.click(screen.getByRole('button', { name: 'Add rule' }));
    const add = calls.find((c) => c.init.method === 'POST' && c.url.endsWith('/workflow-routes'))!;
    expect(JSON.parse(String(add.init.body))).toEqual({
      fromChainKey: 'buy-small',
      toChainKey: 'buy-big',
      minAmountPaise: 7500000,
      requesterRoleKey: 'teacher',
    });
    await userEvent.click(screen.getByRole('button', { name: /^Retire rule for Small spend/ }));
    expect(calls.some((c) => c.url.endsWith('/workflow-routes/r1/retire'))).toBe(true);
  });
});
