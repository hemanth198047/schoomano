import { screen } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import { axeViolations, renderWithApp, stubFetch } from '../test/render';
import { FunnelReport } from './AdmissionFunnel';

const row = (key: string, enq: number, enr: number) => ({
  key,
  label: key,
  enquiries: enq,
  applied: enq,
  offered: enr,
  enrolled: enr,
  lost: 0,
  conversionPercent: enq ? Math.round((enr * 100) / enq) : null,
});

describe('FunnelReport', () => {
  it('shows each source with its share enrolled', async () => {
    stubFetch(() => ({
      body: { bySource: [row('REFERRAL', 4, 2)], byGrade: [row('Grade 10', 4, 2)], total: row('all', 4, 2) },
    }));
    const { container } = renderWithApp(<FunnelReport yearId="y" />);
    expect(await screen.findByText(/4 enquiries, 2 enrolled \(50%\)/)).toBeInTheDocument();
    expect(screen.getByRole('rowheader', { name: 'Referral' })).toBeInTheDocument();
    expect(await axeViolations(container)).toEqual([]);
  });
  it('stays out of the way when there are no enquiries', async () => {
    stubFetch(() => ({ body: { bySource: [], byGrade: [], total: row('all', 0, 0) } }));
    renderWithApp(<FunnelReport yearId="y" />);
    expect(screen.queryByText('Enquiry funnel')).not.toBeInTheDocument();
  });
});
