-- B93 compliance reminders. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);

create function pg_temp.item() returns uuid language sql as $$
  insert into compliance_item (tenant_id, campus_id, title, category, owner_name, created_by)
  values ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'Reminder test ' || gen_random_uuid(), 'OTHER', 'Office', '13000000-0000-4000-8000-000000000001')
  returning id $$;

-- CR1: each stage is claimed once; a new stage or a new due date is claimed again.
do $$ declare i uuid := pg_temp.item(); begin
  if not compliance_reminder_claim(i, current_date + 10, 'DUE_SOON', 7) then raise exception 'CR1 failed: first claim refused'; end if;
  if compliance_reminder_claim(i, current_date + 10, 'DUE_SOON', 7) then raise exception 'CR1 failed: same stage claimed twice'; end if;
  if not compliance_reminder_claim(i, current_date + 10, 'OVERDUE', 7) then raise exception 'CR1 failed: new stage refused'; end if;
  if compliance_reminder_claim(i, current_date + 10, 'OVERDUE', 7) then raise exception 'CR1 failed: overdue repeated at once'; end if;
  if not compliance_reminder_claim(i, current_date + 400, 'DUE_SOON', 7) then raise exception 'CR1 failed: new due date refused'; end if;
  raise notice 'CR1 pass: once per stage and due date';
end $$;

-- CR2: an overdue item is repeated only after the interval; "due soon" never repeats.
do $$ declare i uuid := pg_temp.item(); begin
  perform compliance_reminder_claim(i, current_date - 3, 'OVERDUE', 7);
  reset role;
  update compliance_reminder_state set notified_at = now() - interval '8 days' where item_id = i;
  set local role schoomano_app;
  if not compliance_reminder_claim(i, current_date - 3, 'OVERDUE', 7) then raise exception 'CR2 failed: overdue not repeated after the interval'; end if;
  perform compliance_reminder_claim(i, current_date + 5, 'DUE_SOON', 7);
  reset role;
  update compliance_reminder_state set notified_at = now() - interval '30 days' where item_id = i;
  set local role schoomano_app;
  if compliance_reminder_claim(i, current_date + 5, 'DUE_SOON', 7) then raise exception 'CR2 failed: due soon repeated'; end if;
  raise notice 'CR2 pass: overdue repeats weekly, due soon does not';
end $$;

rollback;
