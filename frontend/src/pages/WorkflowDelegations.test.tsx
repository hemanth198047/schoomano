import { screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it } from 'vitest';
import type { StaffMember, WorkflowDelegation } from '../api/types';
import { axeViolations, renderWithApp, stubFetch } from '../test/render';
import { WorkflowDelegations } from './WorkflowDelegations';

const staff = [
  { personId: 'p2', name: 'Sunita Rao', status: 'ACTIVE' },
  { personId: 'p3', name: 'Gone Away', status: 'LEFT' },
] as StaffMember[];
const given: WorkflowDelegation = {
  id: 'd1',
  roleKey: 'principal',
  delegator: 'Farah',
  delegate: 'Sunita Rao',
  mineToEnd: true,
  forMe: false,
  startsAt: '2026-12-23T04:00:00Z',
  endsAt: '2026-12-30T04:00:00Z',
  reason: 'On leave',
  active: true,
};

describe('WorkflowDelegations', () => {
  it('hands a role over for a number of days and ends a delegation', async () => {
    const calls = stubFetch(() => ({ status: 201, body: {} }));
    const { container } = renderWithApp(
      <WorkflowDelegations
        campusId="c1"
        list={[given]}
        staff={staff}
        myRoles={['principal']}
        onChanged={() => undefined}
      />,
    );
    expect(await axeViolations(container)).toEqual([]);
    expect(screen.getByText(/stands in for you as principal/)).toBeInTheDocument();
    expect(screen.queryByRole('option', { name: 'Gone Away' })).not.toBeInTheDocument();
    const go = screen.getByRole('button', { name: 'Hand over for now' });
    expect(go).toBeDisabled();
    await userEvent.selectOptions(screen.getByLabelText('Colleague'), 'p2');
    await userEvent.click(go);
    const post = calls.find((c) => c.url.endsWith('/workflow-delegations'))!;
    const body = JSON.parse(String(post.init.body));
    expect(body.delegateId).toBe('p2');
    expect(body.roleKey).toBe('principal');
    await userEvent.click(screen.getByRole('button', { name: 'End the delegation to Sunita Rao' }));
    expect(calls.some((c) => c.url.endsWith('/workflow-delegations/d1/end'))).toBe(true);
  });

  it('tells a delegate who they stand in for, with no form when they hold no role', () => {
    renderWithApp(
      <WorkflowDelegations
        campusId="c1"
        list={[{ ...given, forMe: true, mineToEnd: false }]}
        staff={staff}
        myRoles={[]}
        onChanged={() => undefined}
      />,
    );
    expect(screen.getByText('Farah')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Hand over for now' })).not.toBeInTheDocument();
  });
});
