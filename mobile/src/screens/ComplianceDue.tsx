import { useCallback, useEffect, useState } from 'react';
import { ScrollView, TextInput, View } from 'react-native';
import { ApiError, type Client } from '../core/api';
import { approverCampuses } from '../core/approvals';
import { dueLine, evidenceProblem, loadDue, recordDone, todayIst, type DueItem } from '../core/compliance';
import type { Me } from '../core/types';
import { Body, Button, Card, Heading, Notice, colors } from '../ui';

const oops = (e: unknown) => (e instanceof ApiError ? e.detail : 'Something went wrong.');

/** Compliance items that are overdue or due soon, with a button to record that one was done today. */
export function ComplianceDue({ client, me, onBack }: { client: Client; me: Me; onBack: () => void }) {
  const [rows, setRows] = useState<DueItem[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [done, setDone] = useState<string | null>(null);

  const load = useCallback(async () => {
    setError(null);
    try {
      setRows(await loadDue(client, await approverCampuses(client, me)));
    } catch (e) {
      setError(oops(e));
    }
  }, [client, me]);
  useEffect(() => {
    void load();
  }, [load]);

  return (
    <ScrollView contentContainerStyle={{ padding: 16 }}>
      <Heading>Compliance</Heading>
      <Body muted>Overdue and due soon</Body>
      {error && <Notice kind="error">{error}</Notice>}
      {done && <Notice kind="info">{done}</Notice>}
      {rows === null && !error && <Body muted>Loading…</Body>}
      {rows?.length === 0 && <Body>Nothing is overdue or due soon.</Body>}
      {rows?.map((i) => (
        <Item
          key={i.id}
          client={client}
          item={i}
          onDone={(t) => {
            setDone(t);
            void load();
          }}
        />
      ))}
      <View style={{ height: 12 }} />
      <Button label="Refresh" quiet onPress={() => void load()} />
      <Button label="Back" quiet onPress={onBack} />
    </ScrollView>
  );
}

function Item({ client, item, onDone }: { client: Client; item: DueItem; onDone: (text: string) => void }) {
  const [reference, setReference] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  async function go() {
    const problem = evidenceProblem(reference);
    if (problem) return setError(problem);
    setBusy(true);
    setError(null);
    try {
      await recordDone(client, item.id, todayIst(), reference);
      onDone(`Recorded as done today: ${item.title}`);
    } catch (e) {
      setError(oops(e));
    } finally {
      setBusy(false);
    }
  }
  return (
    <Card>
      <Heading>{item.title}</Heading>
      <Body>{`${item.campusName} · ${item.ownerName}`}</Body>
      <Body muted>{dueLine(item)}</Body>
      <TextInput
        accessibilityLabel={`Reference for ${item.title}`}
        placeholder="Certificate or reference (optional)"
        value={reference}
        onChangeText={setReference}
        style={{
          borderWidth: 1,
          borderColor: colors.line,
          borderRadius: 8,
          padding: 12,
          marginVertical: 8,
          backgroundColor: '#fff',
          color: colors.ink,
        }}
      />
      {error && <Notice kind="error">{error}</Notice>}
      <Button label={`Done today: ${item.title}`} busy={busy} onPress={() => void go()} />
    </Card>
  );
}
