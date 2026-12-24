import { screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it } from 'vitest';
import { axeViolations, renderWithApp, stubFetch } from '../test/render';
import { StudentSiblings } from './StudentSiblings';

const sibs = {
  households: ['Rao household'],
  siblings: [
    {
      id: 'b1',
      displayName: 'Vivaan Rao',
      placement: 'Grade 3 A',
      sameHousehold: true,
      guardians: ['Meera'],
    },
    {
      id: 'b2',
      displayName: 'Tara Rao',
      placement: null,
      sameHousehold: false,
      guardians: ['Meera', 'Karan'],
    },
  ],
};

function props(over: Partial<React.ComponentProps<typeof StudentSiblings>> = {}) {
  return { studentId: 's1', studentName: 'Anaya', yearId: 'y1', canManage: true, ...over };
}

describe('brothers and sisters', () => {
  it('lists them and offers linking only to the office', async () => {
    stubFetch(() => ({ body: sibs }));
    const { container, unmount } = renderWithApp(<StudentSiblings {...props()} />);
    expect(await screen.findByText('Household: Rao household')).toBeInTheDocument();
    expect(screen.getByText(/Same household, parents Meera/)).toBeInTheDocument();
    expect(screen.getByText(/Shares a parent, parents Meera and Karan/)).toBeInTheDocument();
    expect(screen.getByText('not placed')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Put Tara Rao in the same household' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Put Vivaan Rao in the same household' })).toBeNull();
    expect(await axeViolations(container)).toEqual([]);
    unmount();
    renderWithApp(<StudentSiblings {...props({ canManage: false })} />);
    await screen.findByText('Household: Rao household');
    expect(screen.queryByRole('button', { name: /household/i })).toBeNull();
    expect(screen.queryByText('Search')).toBeNull();
  });

  it('says so when there are none, and when the load fails', async () => {
    stubFetch(() => ({ body: { households: [], siblings: [] } }));
    const a = renderWithApp(<StudentSiblings {...props()} />);
    expect(await screen.findByText('Not in a household.')).toBeInTheDocument();
    expect(screen.getByText('No brothers or sisters found.')).toBeInTheDocument();
    a.unmount();
    stubFetch(() => ({ status: 500, body: { code: 'x', title: 'Broken', detail: 'Broken' } }));
    renderWithApp(<StudentSiblings {...props()} />);
    expect(await screen.findByRole('alert')).toBeInTheDocument();
  });

  it('links a listed sibling, leaves a household, and shows a refusal', async () => {
    const calls = stubFetch((url, init) => {
      if (url.endsWith('/household') && init.method === 'POST')
        return { status: 409, body: { code: 'x', title: 'No', detail: 'Already in another household.' } };
      return { body: sibs };
    });
    renderWithApp(<StudentSiblings {...props()} />);
    await userEvent.click(await screen.findByRole('button', { name: 'Put Tara Rao in the same household' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('Already in another household.');
    await userEvent.click(screen.getByRole('button', { name: 'Take Anaya out of their household' }));
    expect(calls.some((c) => c.url.endsWith('/students/s1/household/leave'))).toBe(true);
  });

  it('finds a child by name and links them, clearing the search', async () => {
    const calls = stubFetch((url) => {
      if (url.includes('/students?limit=8'))
        return {
          body: {
            students: [
              { id: 's1', schoolRef: 'A1', displayName: 'Anaya Rao', guardians: 2, status: 'ACTIVE' },
              { id: 's9', schoolRef: 'A9', displayName: 'Ishan Rao', guardians: 1, status: 'ACTIVE' },
            ],
          },
        };
      return { body: sibs };
    });
    renderWithApp(<StudentSiblings {...props()} />);
    await screen.findByText('Household: Rao household');
    const search = screen.getByRole('button', { name: 'Search' });
    expect(search).toBeDisabled();
    await userEvent.type(screen.getByLabelText('Find a brother or sister'), 'Rao');
    await userEvent.click(search);
    expect(await screen.findByRole('button', { name: 'Link Ishan Rao' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Link Anaya Rao' })).toBeNull();
    await userEvent.click(screen.getByRole('button', { name: 'Link Ishan Rao' }));
    expect(calls.some((c) => c.url.endsWith('/students/s1/household') && c.init.method === 'POST')).toBe(
      true,
    );
    expect(screen.queryByRole('button', { name: 'Link Ishan Rao' })).toBeNull();
  });
});
