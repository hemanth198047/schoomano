-- B196 / M26: triggers. A campus can say "when a compliance item is overdue (or an invoice is overdue by N days), open an
-- approval request on this chain". A background job opens at most one request per trigger and subject (a compliance item
-- and its due date, or an invoice), on behalf of the person who set the trigger up, so that person cannot decide it.
-- Triggers are never edited, only retired. Two events exist; more are added in code, not by schools.

create table workflow_trigger (
  id          uuid primary key default gen_random_uuid(),
  tenant_id   uuid not null references tenant(id),
  campus_id   uuid not null,
  event       text not null check (event in ('COMPLIANCE_OVERDUE','INVOICE_OVERDUE')),
  chain_key   text not null check (chain_key ~ '^[a-z][a-z0-9-]{2,40}$'),
  after_days  int not null default 0 check (after_days between 0 and 365),
  created_by  uuid not null,
  created_at  timestamptz not null default clock_timestamp(),
  retired_at  timestamptz,
  unique (tenant_id, id),
  foreign key (tenant_id, campus_id) references campus(tenant_id, id),
  foreign key (tenant_id, created_by) references person(tenant_id, id)
);
create unique index workflow_trigger_one_active on workflow_trigger (tenant_id, campus_id, event, chain_key) where retired_at is null;

create table workflow_trigger_fire (
  id          uuid primary key default gen_random_uuid(),
  tenant_id   uuid not null references tenant(id),
  trigger_id  uuid not null,
  subject_key text not null check (char_length(subject_key) between 1 and 120),
  request_id  uuid not null,
  fired_at    timestamptz not null default clock_timestamp(),
  unique (tenant_id, trigger_id, subject_key),
  foreign key (tenant_id, trigger_id) references workflow_trigger(tenant_id, id),
  foreign key (tenant_id, request_id) references workflow_request(tenant_id, id)
);

create function workflow_trigger_guard() returns trigger language plpgsql as $$
begin
  if tg_table_name = 'workflow_trigger_fire' then
    if tg_op <> 'INSERT' then raise exception 'what a trigger opened is kept' using errcode = 'check_violation'; end if;
    return new;
  end if;
  if tg_op = 'DELETE' then raise exception 'triggers are kept' using errcode = 'check_violation'; end if;
  if tg_op = 'UPDATE' then
    if (new.campus_id, new.event, new.chain_key, new.after_days, new.created_by) is distinct from (old.campus_id, old.event, old.chain_key, old.after_days, old.created_by) then
      raise exception 'a trigger cannot be edited, retire it and add another' using errcode = 'check_violation'; end if;
    if old.retired_at is not null and new.retired_at is distinct from old.retired_at then
      raise exception 'this trigger is already retired' using errcode = 'check_violation'; end if;
    return new;
  end if;
  if new.retired_at is not null then raise exception 'a trigger starts active' using errcode = 'check_violation'; end if;
  if not exists (select 1 from workflow_definition d where d.tenant_id = new.tenant_id and d.campus_id = new.campus_id and d.chain_key = new.chain_key) then
    raise exception 'the chain must exist on this campus' using errcode = 'check_violation'; end if;
  if (select count(*) from workflow_trigger t where t.tenant_id = new.tenant_id and t.campus_id = new.campus_id and t.retired_at is null) >= 5 then
    raise exception 'a campus can have at most 5 triggers' using errcode = 'check_violation'; end if;
  return new;
end $$;
create trigger workflow_trigger_check before insert or update or delete on workflow_trigger for each row execute function workflow_trigger_guard();
create trigger workflow_trigger_fire_check before insert or update or delete on workflow_trigger_fire for each row execute function workflow_trigger_guard();

do $$ declare t text; begin
  foreach t in array array['workflow_trigger','workflow_trigger_fire'] loop
    execute format('alter table %I enable row level security', t);
    execute format('alter table %I force row level security', t);
    execute format('create policy tenant_isolation on %I using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant())', t);
  end loop;
end $$;
grant select, insert, update (retired_at) on workflow_trigger to schoomano_app;
grant select, insert on workflow_trigger_fire to schoomano_app;

-- Opens the requests that active triggers of the current school call for (at most 20 per trigger per pass) and returns their ids.
-- Compliance items and invoices of the trigger's own campus only; a trigger whose chain has no published version waits.
create function workflow_triggers_run() returns setof uuid language plpgsql as $$
declare t record; m record; def uuid; req uuid; today date := (now() at time zone 'Asia/Kolkata')::date;
begin
  for t in select * from workflow_trigger where retired_at is null order by created_at loop
    select d.id into def from workflow_definition d where d.tenant_id = t.tenant_id and d.campus_id = t.campus_id and d.chain_key = t.chain_key and d.status = 'PUBLISHED';
    continue when def is null;
    for m in
      select x.key, x.subject, x.details from (
        select i.id::text || ':' || i.next_due_on::text as key, left('Overdue: ' || i.title, 160) as subject,
               'Compliance item "' || i.title || '" (owner ' || i.owner_name || ') was due on ' || i.next_due_on::text || '.' as details
          from compliance_item i
         where t.event = 'COMPLIANCE_OVERDUE' and i.tenant_id = t.tenant_id and i.campus_id = t.campus_id and i.status = 'ACTIVE'
           and i.next_due_on is not null and i.next_due_on <= today - t.after_days
        union all
        select i.id::text, left('Overdue invoice ' || i.number, 160),
               'Invoice ' || i.number || ' was due on ' || i.due_on::text || '; ' || ((i.total_paise - i.paid_paise) / 100)::text || ' rupees are still unpaid.'
          from invoice i
         where t.event = 'INVOICE_OVERDUE' and i.tenant_id = t.tenant_id and i.campus_id = t.campus_id and i.status in ('ISSUED','PARTIALLY_PAID')
           and i.due_on <= today - t.after_days
      ) x
      where not exists (select 1 from workflow_trigger_fire f where f.tenant_id = t.tenant_id and f.trigger_id = t.id and f.subject_key = x.key)
      order by x.key limit 20
    loop
      insert into workflow_request (tenant_id, campus_id, definition_id, requester_id, subject, details)
        values (t.tenant_id, t.campus_id, def, t.created_by, m.subject, m.details) returning id into req;
      insert into workflow_trigger_fire (tenant_id, trigger_id, subject_key, request_id) values (t.tenant_id, t.id, m.key, req);
      return next req;
    end loop;
  end loop;
end $$;
grant execute on function workflow_triggers_run() to schoomano_app;
