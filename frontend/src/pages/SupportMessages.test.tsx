import { screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it } from 'vitest';
import { axeViolations, renderWithApp, stubFetch } from '../test/render';
import { CaseShares, GuardianSupportMessages } from './SupportMessages';

const share = {
  id: 's1',
  caseId: 'c',
  summary: 'We have started extra reading help.',
  by: 'Asha',
  at: '2026-12-01T10:00:00Z',
  withdrawn: false,
};

describe('support messages', () => {
  it('shows a guardian the messages, and nothing when there are none', async () => {
    stubFetch(() => ({ body: [share] }));
    const { container, unmount } = renderWithApp(<GuardianSupportMessages studentId="s" childName="Anaya" />);
    expect(await screen.findByText(/extra reading help/)).toBeInTheDocument();
    expect(await axeViolations(container)).toEqual([]);
    unmount();
    stubFetch(() => ({ body: [] }));
    renderWithApp(<GuardianSupportMessages studentId="s" childName="Anaya" />);
    expect(screen.queryByText(/Messages from the school/)).not.toBeInTheDocument();
  });

  it('lets staff share and withdraw a message', async () => {
    const calls = stubFetch((_u, init) => (init.method === 'POST' ? { body: share } : { body: [share] }));
    const user = userEvent.setup();
    renderWithApp(<CaseShares caseId="c" closed={false} />);
    await user.type(await screen.findByLabelText(/Message for guardians/), 'Review meeting on Friday');
    await user.click(screen.getByRole('button', { name: 'Share with guardians' }));
    expect(
      JSON.parse(String(calls.find((c) => c.url.endsWith('/shares') && c.init.method === 'POST')?.init.body)),
    ).toEqual({ summary: 'Review meeting on Friday' });
    await user.click(screen.getByRole('button', { name: /Withdraw/ }));
    expect(calls.some((c) => c.url.endsWith('/support-shares/s1/withdraw'))).toBe(true);
  });
});
