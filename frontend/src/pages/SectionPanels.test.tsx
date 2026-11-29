import { screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it } from 'vitest';
import type { Me } from '../api/types';
import { renderWithApp, stubFetch } from '../test/render';
import { SectionPanels } from './SectionPanels';

const admin: Me = {
  personId: 'p1',
  displayName: 'Asha',
  tenant: { id: 't', slug: 'demo', name: 'Nilgiri' },
  roles: [{ roleKey: 'group_admin', scopeLevel: 'GROUP', scopeId: 't', scopeName: 'Nilgiri' }],
  children: [],
  policyVersion: 'test',
};
const teacher: Me = {
  ...admin,
  roles: [{ roleKey: 'teacher', scopeLevel: 'CAMPUS', scopeId: 'n', scopeName: 'N' }],
};

const report = {
  sectionLabel: 'Grade 5 A',
  daysTaken: 3,
  students: [
    {
      studentId: 's1',
      schoolRef: 'A1',
      name: 'Anaya Rao',
      present: 2,
      late: 1,
      absent: 0,
      leave: 0,
      percent: 100,
    },
    {
      studentId: 's2',
      schoolRef: 'A2',
      name: 'Dev Nair',
      present: 0,
      late: 0,
      absent: 0,
      leave: 0,
      percent: null,
    },
  ],
};
const ravi = { id: 'c1', teacherPersonId: 'r1', teacherName: 'Ravi Kumar' };
const server = (url: string, init: { method?: string }) => {
  if (url.includes('/attendance/report')) return { body: report };
  if (url.endsWith('/class-teachers') && init.method === 'POST') return { status: 201, body: [ravi] };
  if (url.endsWith('/end')) return { body: [] };
  if (url.endsWith('/class-teachers')) return { body: [ravi] };
  if (url.endsWith('/staff'))
    return {
      body: [
        { personId: 'r1', displayName: 'Ravi Kumar', roles: [{ roleKey: 'teacher' }] },
        { personId: 's9', displayName: 'Sunita Rao', roles: [{ roleKey: 'teacher' }] },
      ],
    };
  return { status: 404, body: { code: 'not_found', detail: 'no' } };
};

describe('SectionPanels', () => {
  it('shows the report with a dash where nothing was counted', async () => {
    stubFetch(server);
    renderWithApp(<SectionPanels me={teacher} sectionId="sec" />);
    expect(await screen.findByText('Anaya Rao')).toBeInTheDocument();
    expect(screen.getByText('100%')).toBeInTheDocument();
    expect(screen.getByText('—')).toBeInTheDocument();
    expect(screen.getByText(/taken on 3 days/)).toBeInTheDocument();
  });

  it('lets only a teacher see the list, without any assign or end controls', async () => {
    const calls = stubFetch(server);
    renderWithApp(<SectionPanels me={teacher} sectionId="sec" />);
    expect(await screen.findByText(/Ravi Kumar/)).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /End Ravi/ })).not.toBeInTheDocument();
    expect(screen.queryByLabelText('Add a class teacher')).not.toBeInTheDocument();
    expect(calls.some((c) => c.url.endsWith('/staff'))).toBe(false);
  });

  it('lets a group administrator add another teacher and end one with a reason', async () => {
    const calls = stubFetch(server);
    const user = userEvent.setup();
    renderWithApp(<SectionPanels me={admin} sectionId="sec" />);
    await screen.findByText(/Ravi Kumar/);
    const picker = await screen.findByLabelText('Add a class teacher');
    expect(screen.queryByRole('option', { name: 'Ravi Kumar' })).not.toBeInTheDocument();
    await user.selectOptions(picker, 'Sunita Rao');
    await user.click(screen.getByRole('button', { name: 'Add' }));
    const post = calls.find((c) => c.init.method === 'POST' && c.url.endsWith('/class-teachers'));
    expect(JSON.parse(String(post?.init.body))).toEqual({ teacherPersonId: 's9' });

    await user.click(screen.getByRole('button', { name: 'End Ravi Kumar as class teacher' }));
    await user.type(screen.getByLabelText(/Why does this end/), 'short');
    await user.click(screen.getByRole('button', { name: 'End as class teacher' }));
    expect(screen.getByRole('alert')).toHaveTextContent('at least 10 characters');
    await user.clear(screen.getByLabelText(/Why does this end/));
    await user.type(screen.getByLabelText(/Why does this end/), 'Moved to Grade 6');
    await user.click(screen.getByRole('button', { name: 'End as class teacher' }));
    expect(calls.some((c) => c.url.endsWith('/class-teachers/c1/end'))).toBe(true);
  });
});
