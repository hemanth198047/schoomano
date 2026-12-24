import { screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it } from 'vitest';
import { renderWithApp, stubFetch } from '../test/render';
import { StudentMergePanel } from './StudentMergePanel';

describe('StudentMergePanel', () => {
  it('merges into the chosen record with a reason', async () => {
    const calls = stubFetch((url: string, init: { method?: string }) => {
      if (url.includes('/students?'))
        return {
          body: {
            students: [
              { id: 'k1', schoolRef: 'S-1', displayName: 'Anaya Rao', guardians: 1, status: 'ENROLLED' },
            ],
          },
        };
      if (url.endsWith('/merge') && init.method === 'POST')
        return { status: 201, body: { linksMoved: 1, linksEnded: 1 } };
      return { status: 404, body: { code: 'not_found', detail: 'no' } };
    });
    renderWithApp(<StudentMergePanel studentId="d1" studentName="Anaya Dup" yearId="y1" />);
    await userEvent.type(screen.getByLabelText('Find the record to keep'), 'Anaya');
    await userEvent.click(screen.getByRole('button', { name: 'Search' }));
    await userEvent.click(await screen.findByRole('button', { name: 'Keep Anaya Rao' }));
    await userEvent.type(screen.getByLabelText('Why are these the same child'), 'Entered twice');
    await userEvent.click(screen.getByRole('button', { name: 'Merge into this record' }));
    expect(await screen.findByText(/Merged into Anaya Rao/)).toBeInTheDocument();
    expect(calls.some((c) => c.url.endsWith('/students/d1/merge') && c.init.method === 'POST')).toBe(true);
  });
});
