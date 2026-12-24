import { useCallback, useEffect, useState } from 'react';
import { ScrollView, View } from 'react-native';
import { ApiError, type Client } from '../core/api';
import { approverCampuses } from '../core/approvals';
import { feeLine, loadFigures, percentText, type CampusFigures } from '../core/figures';
import type { Me } from '../core/types';
import { Body, Button, Card, Heading, Notice } from '../ui';

/** The week's attendance and fee figures for each campus the person looks after. */
export function Figures({ client, me, onBack }: { client: Client; me: Me; onBack: () => void }) {
  const [rows, setRows] = useState<CampusFigures[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const load = useCallback(async () => {
    setError(null);
    try {
      setRows(await loadFigures(client, await approverCampuses(client, me)));
    } catch (e) {
      setError(e instanceof ApiError ? e.detail : 'Something went wrong.');
    }
  }, [client, me]);
  useEffect(() => {
    void load();
  }, [load]);
  return (
    <ScrollView contentContainerStyle={{ padding: 16 }}>
      <Heading>This week</Heading>
      <Body muted>The last seven days</Body>
      {error && <Notice kind="error">{error}</Notice>}
      {rows === null && !error && <Body muted>Loading…</Body>}
      {rows?.length === 0 && <Body>No figures are available to you.</Body>}
      {rows?.map((f) => (
        <Card key={f.campusName}>
          <Heading>{f.campusName}</Heading>
          <Body>{`${f.enrolled} enrolled, ${f.yearLabel}`}</Body>
          <Body strong>{`Attendance ${percentText(f.attendancePercent)}`}</Body>
          {f.lowestClasses.length > 0 && (
            <Body
              muted
            >{`Lowest: ${f.lowestClasses.map((c) => `${c.section} ${c.percent.toFixed(1)}%`).join(', ')}`}</Body>
          )}
          <Body>{feeLine(f)}</Body>
        </Card>
      ))}
      <View style={{ height: 12 }} />
      <Button label="Refresh" quiet onPress={() => void load()} />
      <Button label="Back" quiet onPress={onBack} />
    </ScrollView>
  );
}
