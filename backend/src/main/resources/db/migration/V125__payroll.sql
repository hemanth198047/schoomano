-- B167 / M16 payroll records. One record per staff member and month: basic pay, allowances and deductions in paise, with the net
-- worked out by the database. A record is a draft (amounts can change, or it can be removed) until it is marked paid, after which
-- it is final. A record can only be made for a month the person was in service.
create table payroll_entry (
  id               uuid primary key default gen_random_uuid(),
  tenant_id        uuid not null references tenant(id),
  campus_id        uuid not null,
  person_id        uuid not null,
  month            date not null check (month = date_trunc('month', month)::date),
  basic_paise      bigint not null check (basic_paise >= 0),
  allowances_paise bigint not null default 0 check (allowances_paise >= 0),
  deductions_paise bigint not null default 0 check (deductions_paise >= 0),
  net_paise        bigint generated always as (basic_paise + allowances_paise - deductions_paise) stored,
  note             text check (note is null or char_length(note) <= 300),
  status           text not null default 'DRAFT' check (status in ('DRAFT','PAID')),
  paid_on          date,
  paid_by          uuid,
  created_by       uuid not null,
  created_at       timestamptz not null default now(),
  unique (tenant_id, id),
  unique (tenant_id, person_id, month),
  foreign key (tenant_id, campus_id) references campus(tenant_id, id),
  foreign key (tenant_id, person_id) references person(tenant_id, id),
  foreign key (tenant_id, created_by) references person(tenant_id, id),
  foreign key (tenant_id, paid_by) references person(tenant_id, id),
  check (net_paise >= 0),
  check ((status = 'PAID') = (paid_on is not null and paid_by is not null))
);
create index payroll_by_month on payroll_entry (tenant_id, campus_id, month);
alter table payroll_entry enable row level security;
alter table payroll_entry force row level security;
create policy tenant_isolation on payroll_entry using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
grant select, insert, delete, update (basic_paise, allowances_paise, deductions_paise, note, status, paid_on, paid_by) on payroll_entry to schoomano_app;

create function payroll_entry_guard() returns trigger language plpgsql as $$
declare joined date; gone date;
begin
  if tg_op = 'DELETE' then
    if old.status = 'PAID' then raise exception 'a paid record is final' using errcode = 'check_violation'; end if;
    return old;
  end if;
  if tg_op = 'INSERT' then
    select joined_on, left_on into joined, gone from staff_profile where tenant_id = new.tenant_id and person_id = new.person_id and campus_id = new.campus_id;
    if not found then raise exception 'not a staff member of this campus' using errcode = 'check_violation'; end if;
    if new.month < date_trunc('month', joined)::date or (gone is not null and new.month > date_trunc('month', gone)::date) then
      raise exception 'the person was not in service that month' using errcode = 'check_violation';
    end if;
    if new.status <> 'DRAFT' then raise exception 'a record starts as a draft' using errcode = 'check_violation'; end if;
    return new;
  end if;
  if old.status = 'PAID' then raise exception 'a paid record is final' using errcode = 'check_violation'; end if;
  if new.status = 'PAID' and new.paid_on > (now() at time zone 'Asia/Kolkata')::date then
    raise exception 'a record cannot be paid on a future day' using errcode = 'check_violation';
  end if;
  if (new.tenant_id, new.campus_id, new.person_id, new.month, new.created_by, new.created_at) is distinct from
     (old.tenant_id, old.campus_id, old.person_id, old.month, old.created_by, old.created_at) then
    raise exception 'who and which month cannot change' using errcode = 'check_violation';
  end if;
  return new;
end $$;
create trigger payroll_entry_guard before insert or update or delete on payroll_entry for each row execute function payroll_entry_guard();
