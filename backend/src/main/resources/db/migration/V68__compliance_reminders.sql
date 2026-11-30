-- B93 compliance reminders (M24): the register reminds the people who run the campus before an obligation falls due,
-- after it is missed, and again to the group's leadership when it stays missed.
--  * One state row per item remembers the due date and stage last reminded, so a reminder goes out once per stage.
--  * A new due date (evidence recorded) starts again. An overdue item is repeated at a set interval, not every pass.
--  * compliance_reminder_claim() is the single conditional write that decides whether this pass should send; with several
--    instances running, only one gets "true".

create table compliance_reminder_state (
  tenant_id   uuid not null references tenant(id),
  item_id     uuid not null,
  due_on      date not null,
  stage       text not null check (stage in ('DUE_SOON','OVERDUE','ESCALATED')),
  notified_at timestamptz not null default now(),
  primary key (tenant_id, item_id),
  foreign key (tenant_id, item_id) references compliance_item(tenant_id, id)
);

alter table compliance_reminder_state enable row level security;
alter table compliance_reminder_state force row level security;
create policy tenant_isolation on compliance_reminder_state using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
grant select, insert, update on compliance_reminder_state to schoomano_app;

create function compliance_reminder_claim(p_item uuid, p_due date, p_stage text, p_repeat_days int) returns boolean
  language plpgsql as $$
declare n int;
begin
  insert into compliance_reminder_state as s (tenant_id, item_id, due_on, stage, notified_at)
  values (app_current_tenant(), p_item, p_due, p_stage, now())
  on conflict (tenant_id, item_id) do update
     set due_on = excluded.due_on, stage = excluded.stage, notified_at = now()
   where s.due_on is distinct from excluded.due_on
      or s.stage <> excluded.stage
      or (excluded.stage <> 'DUE_SOON' and s.notified_at < now() - make_interval(days => p_repeat_days));
  get diagnostics n = row_count;
  return n > 0;
end $$;
grant execute on function compliance_reminder_claim(uuid, date, text, int) to schoomano_app;
