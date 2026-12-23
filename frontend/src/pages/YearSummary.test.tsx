import { screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it } from 'vitest';
import { axeViolations, renderWithApp, stubFetch } from '../test/render';
import { YearSummary } from './YearSummary';

describe('YearSummary', () => {
  it('saves term weights and shows why the year is not ready', async () => {
    const calls = stubFetch((url, init) => {
      if (url.endsWith('/term-weights') && init.method === 'PUT') return { body: [] };
      if (url.endsWith('/term-weights'))
        return {
          body: [
            { termId: 't1', label: 'Term 1', weightPercent: 0 },
            { termId: 't2', label: 'Term 2', weightPercent: 0 },
          ],
        };
      return { body: { sectionId: 's', ready: false, blockers: ['Term 1: Not locked yet.'], students: [] } };
    });
    const user = userEvent.setup();
    const { container } = renderWithApp(
      <YearSummary sectionId="s" yearId="y" programmeId="p" canSetWeights />,
    );
    expect(await screen.findByText('Term 1: Not locked yet.')).toBeInTheDocument();
    await user.type(screen.getByLabelText('Weight of Term 1 (percent)'), '40');
    await user.type(screen.getByLabelText('Weight of Term 2 (percent)'), '60');
    await user.click(screen.getByRole('button', { name: 'Save term weights' }));
    const put = calls.find((c) => c.init.method === 'PUT');
    expect(JSON.parse(String(put?.init.body))).toEqual({
      weights: [
        { termId: 't1', weightPercent: 40 },
        { termId: 't2', weightPercent: 60 },
      ],
    });
    expect(await axeViolations(container)).toEqual([]);
  });

  it('shows the year percentage once every term is ready', async () => {
    stubFetch((url) =>
      url.endsWith('/term-weights')
        ? { body: [{ termId: 't1', label: 'Term 1', weightPercent: 100 }] }
        : {
            body: {
              sectionId: 's',
              ready: true,
              blockers: [],
              students: [
                {
                  studentId: 'a',
                  name: 'Anaya',
                  overallPercent: 76,
                  grade: 'B1',
                  rank: 1,
                  terms: [{ termId: 't1', label: 'Term 1', weightPercent: 100, percent: 76 }],
                },
              ],
            },
          },
    );
    renderWithApp(<YearSummary sectionId="s" yearId="y" programmeId="p" canSetWeights={false} />);
    expect(await screen.findByText(/76% \(Term 1 76%\)/)).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Save term weights' })).not.toBeInTheDocument();
  });
});
