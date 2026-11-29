import { screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it, vi } from 'vitest';
import { axeViolations, renderWithApp, stubFetch } from '../test/render';
import { TimetableImport } from './TimetableImport';

const goodPreview = {
  toAdd: 1,
  unchanged: 1,
  problems: 0,
  fileProblem: null,
  canImport: true,
  rows: [
    {
      line: 2,
      status: 'NEW',
      message: null,
      classLabel: 'Grade 6 A',
      day: 'Mon',
      period: '1',
      subject: 'Mathematics',
      teacher: 'Ravi',
      room: '',
    },
    {
      line: 3,
      status: 'SAME',
      message: null,
      classLabel: 'Grade 6 A',
      day: 'Mon',
      period: '2',
      subject: 'Science',
      teacher: 'Ravi',
      room: '',
    },
  ],
};

describe('TimetableImport', () => {
  it('checks the file, shows each row, then imports and tells the page to reload', async () => {
    const calls: string[] = [];
    stubFetch((url, init) => {
      calls.push(`${init?.method} ${url}`);
      if (url.endsWith('/import/preview')) return { body: goodPreview };
      if (url.endsWith('/import')) return { body: { added: 1, unchanged: 1 } };
      return { status: 404, body: { code: 'not_found', detail: 'no' } };
    });
    const onImported = vi.fn();
    const { container } = renderWithApp(<TimetableImport yearId="y1" onImported={onImported} />);
    expect(screen.getByRole('button', { name: 'Check the file' })).toBeDisabled();
    await userEvent.type(screen.getByLabelText('Or paste the lessons here'), 'a,b');
    await userEvent.click(screen.getByRole('button', { name: 'Check the file' }));
    expect(await screen.findByText('1 to add, 1 already there, 0 to fix.')).toBeInTheDocument();
    expect(screen.getByText('New')).toBeInTheDocument();
    expect(screen.getByText('Already there')).toBeInTheDocument();
    expect(await axeViolations(container)).toEqual([]);
    await userEvent.click(screen.getByRole('button', { name: 'Import 1 lesson' }));
    expect(await screen.findByText('Imported 1 lesson; 1 were already there.')).toBeInTheDocument();
    expect(onImported).toHaveBeenCalledTimes(1);
    expect(calls).toEqual([
      'POST http://api.test/api/v1/academic-years/y1/timetable/import/preview',
      'POST http://api.test/api/v1/academic-years/y1/timetable/import',
    ]);
  });

  it('keeps Import disabled while any row has a problem, and says what is wrong', async () => {
    stubFetch(() => ({
      body: {
        ...goodPreview,
        toAdd: 1,
        problems: 1,
        canImport: false,
        rows: [
          { ...goodPreview.rows[0] },
          {
            ...goodPreview.rows[1],
            status: 'PROBLEM',
            message: 'No teacher called "Nobody" at this campus.',
          },
        ],
      },
    }));
    renderWithApp(<TimetableImport yearId="y1" onImported={() => undefined} />);
    await userEvent.type(screen.getByLabelText('Or paste the lessons here'), 'x');
    await userEvent.click(screen.getByRole('button', { name: 'Check the file' }));
    expect(await screen.findByText(/No teacher called "Nobody"/)).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Import 1 lesson' })).toBeDisabled();
  });

  it('shows a whole-file problem and clears the preview when the text changes', async () => {
    stubFetch(() => ({
      body: {
        toAdd: 0,
        unchanged: 0,
        problems: 0,
        fileProblem: 'The file is empty.',
        canImport: false,
        rows: [],
      },
    }));
    renderWithApp(<TimetableImport yearId="y1" onImported={() => undefined} />);
    await userEvent.type(screen.getByLabelText('Or paste the lessons here'), 'x');
    await userEvent.click(screen.getByRole('button', { name: 'Check the file' }));
    expect(await screen.findByText('The file is empty.')).toBeInTheDocument();
    await userEvent.type(screen.getByLabelText('Or paste the lessons here'), 'y');
    expect(screen.queryByText('The file is empty.')).not.toBeInTheDocument();
  });

  it('lists the lines to fix when the server refuses the import', async () => {
    stubFetch((url) =>
      url.endsWith('/import/preview')
        ? { body: goodPreview }
        : {
            status: 409,
            body: {
              code: 'import_rejected',
              detail: 'Some lessons in the file need fixing. Nothing was saved.',
              problems: ['Line 3: This class already has a different lesson in that period.'],
            },
          },
    );
    renderWithApp(<TimetableImport yearId="y1" onImported={() => undefined} />);
    await userEvent.type(screen.getByLabelText('Or paste the lessons here'), 'x');
    await userEvent.click(screen.getByRole('button', { name: 'Check the file' }));
    await userEvent.click(await screen.findByRole('button', { name: 'Import 1 lesson' }));
    expect(await screen.findByText(/Line 3: This class already has a different lesson/)).toBeInTheDocument();
  });
});
