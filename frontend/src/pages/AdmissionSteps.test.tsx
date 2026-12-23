import { screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it } from 'vitest';
import { axeViolations, renderWithApp, stubFetch } from '../test/render';
import { StepsToggle } from './AdmissionSteps';

describe('StepsToggle', () => {
  it('lists steps and records one with a result', async () => {
    const calls = stubFetch((_url, init) => {
      if (init.method === 'POST') return { body: {} };
      return {
        body: [
          {
            id: 's1',
            applicationId: 'a',
            kind: 'ENTRANCE_TEST',
            scheduledOn: '2026-12-20',
            status: 'SCHEDULED',
            result: null,
            score: null,
            note: null,
          },
        ],
      };
    });
    const user = userEvent.setup();
    const { container } = renderWithApp(<StepsToggle applicationId="a" childName="Asha" canManage live />);
    await user.click(screen.getByRole('button', { name: 'Tests and interviews for Asha' }));
    expect(await screen.findByText(/Entrance test on/)).toBeInTheDocument();
    expect(await axeViolations(container)).toEqual([]);
    await user.type(screen.getByLabelText(/Score out of 100/), '75');
    await user.click(screen.getByRole('button', { name: /Record entrance test on/ }));
    const post = calls.find((c) => c.url.endsWith('/admission-steps/s1/record'));
    expect(JSON.parse(String(post?.init.body))).toEqual({ result: 'PASS', score: 75 });
  });
});
