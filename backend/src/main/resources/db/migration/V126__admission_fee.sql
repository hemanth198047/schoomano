-- B168 / M02 application fee. An application can carry one fee (set while it is due), which is then recorded as paid (with how
-- and a reference) or waived (with a reason), once. Never deleted.
create table admission_fee (
  id             uuid primary key default gen_random_uuid(),
  tenant_id      uuid not null references tenant(id),
  application_id uuid not null,
  amount_paise   bigint not null check (amount_paise between 100 and 10000000),
  status         text not null default 'DUE' check (status in ('DUE','PAID','WAIVED')),
  method         text check (method is null or method in ('CASH','UPI','CARD','CHEQUE','OTHER')),
  reference      text check (reference is null or char_length(reference) <= 80),
  waive_reason   text check (waive_reason is null or char_length(btrim(waive_reason)) between 5 and 300),
  closed_on      date,
  closed_by      uuid,
  created_by     uuid not null,
  created_at     timestamptz not null default now(),
  unique (tenant_id, application_id),
  foreign key (tenant_id, application_id) references admission_application(tenant_id, id),
  foreign key (tenant_id, created_by) references person(tenant_id, id),
  foreign key (tenant_id, closed_by) references person(tenant_id, id),
  check ((status = 'DUE') = (closed_on is null and closed_by is null)),
  check ((status = 'PAID') = (method is not null)),
  check ((status = 'WAIVED') = (waive_reason is not null))
);
alter table admission_fee enable row level security;
alter table admission_fee force row level security;
create policy tenant_isolation on admission_fee using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
grant select, insert, update (amount_paise, status, method, reference, waive_reason, closed_on, closed_by) on admission_fee to schoomano_app;

create function admission_fee_guard() returns trigger language plpgsql as $$
begin
  if tg_op = 'DELETE' then raise exception 'application fees are kept' using errcode = 'check_violation'; end if;
  if tg_op = 'INSERT' then
    if new.status <> 'DUE' then raise exception 'a fee starts due' using errcode = 'check_violation'; end if;
    if (select status from admission_application where tenant_id = new.tenant_id and id = new.application_id) in ('DECLINED','WITHDRAWN','REJECTED') then
      raise exception 'the application is closed' using errcode = 'check_violation';
    end if;
    return new;
  end if;
  if old.status <> 'DUE' then raise exception 'a settled fee is final' using errcode = 'check_violation'; end if;
  if new.status = 'DUE' and (new.tenant_id, new.application_id, new.created_by, new.created_at) is distinct from (old.tenant_id, old.application_id, old.created_by, old.created_at) then
    raise exception 'only the amount can change while due' using errcode = 'check_violation';
  end if;
  if new.status <> 'DUE' and new.amount_paise <> old.amount_paise then raise exception 'the amount cannot change when settling' using errcode = 'check_violation'; end if;
  if new.closed_on is not null and new.closed_on > (now() at time zone 'Asia/Kolkata')::date then raise exception 'cannot settle on a future day' using errcode = 'check_violation'; end if;
  return new;
end $$;
create trigger admission_fee_guard before insert or update or delete on admission_fee for each row execute function admission_fee_guard();
