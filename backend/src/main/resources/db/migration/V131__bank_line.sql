-- B174: bank statement lines for a campus, matched one by one to the money the school recorded (a fee payment, a refund or a vendor payment).
-- A line is never edited; it is only matched or unmatched. A match must agree with the school's record in campus, direction and amount.
create table bank_line (
  id           uuid primary key default gen_random_uuid(),
  tenant_id    uuid not null references tenant(id),
  campus_id    uuid not null,
  on_date      date not null,
  description  text not null check (char_length(btrim(description)) between 1 and 200),
  amount_paise bigint not null check (amount_paise <> 0),
  reference    text check (reference is null or char_length(reference) <= 100),
  dedupe_key   text not null,
  matched_kind text check (matched_kind in ('PAYMENT','REFUND','VENDOR_PAYMENT')),
  matched_id   uuid,
  matched_by   uuid,
  matched_at   timestamptz,
  created_by   uuid not null,
  created_at   timestamptz not null default now(),
  unique (tenant_id, id),
  unique (tenant_id, campus_id, dedupe_key),
  foreign key (tenant_id, campus_id) references campus(tenant_id, id),
  foreign key (tenant_id, created_by) references person(tenant_id, id),
  check ((matched_kind is null) = (matched_id is null) and (matched_id is null) = (matched_at is null) and (matched_at is null) = (matched_by is null))
);
create unique index bank_line_one_match on bank_line (tenant_id, matched_kind, matched_id) where matched_id is not null;
create index bank_line_by_date on bank_line (tenant_id, campus_id, on_date);

create function bank_line_guard() returns trigger language plpgsql as $$
declare src_campus uuid; src_amount bigint;
begin
  if tg_op = 'DELETE' then raise exception 'bank lines are kept' using errcode = 'check_violation'; end if;
  if tg_op = 'INSERT' then
    if new.matched_id is not null then raise exception 'a line is matched after it is entered' using errcode = 'check_violation'; end if;
    return new;
  end if;
  if (new.id, new.tenant_id, new.campus_id, new.on_date, new.description, new.amount_paise, new.reference, new.dedupe_key, new.created_by, new.created_at)
     is distinct from (old.id, old.tenant_id, old.campus_id, old.on_date, old.description, old.amount_paise, old.reference, old.dedupe_key, old.created_by, old.created_at) then
    raise exception 'a bank line cannot be edited' using errcode = 'check_violation';
  end if;
  if new.matched_id is null then return new; end if;
  if old.matched_id is not null then raise exception 'unmatch the line before matching it again' using errcode = 'check_violation'; end if;
  if new.matched_kind = 'PAYMENT' then
    select i.campus_id, p.amount_paise into src_campus, src_amount from payment p join invoice i on i.tenant_id = p.tenant_id and i.id = p.invoice_id
     where p.tenant_id = new.tenant_id and p.id = new.matched_id and p.status = 'SUCCEEDED';
  elsif new.matched_kind = 'REFUND' then
    select i.campus_id, -r.amount_paise into src_campus, src_amount from payment_refund r join invoice i on i.tenant_id = r.tenant_id and i.id = r.invoice_id
     where r.tenant_id = new.tenant_id and r.id = new.matched_id;
  else
    select pr.campus_id, -v.amount_paise into src_campus, src_amount from vendor_payment v join purchase_request pr on pr.tenant_id = v.tenant_id and pr.id = v.request_id
     where v.tenant_id = new.tenant_id and v.id = new.matched_id;
  end if;
  if src_campus is null then raise exception 'that record does not exist' using errcode = 'check_violation'; end if;
  if src_campus <> new.campus_id then raise exception 'that record belongs to another campus' using errcode = 'check_violation'; end if;
  if src_amount <> new.amount_paise then raise exception 'the amount does not agree with that record' using errcode = 'check_violation'; end if;
  return new;
end $$;
create trigger bank_line_check before insert or update or delete on bank_line for each row execute function bank_line_guard();

alter table bank_line enable row level security;
alter table bank_line force row level security;
create policy tenant_isolation on bank_line using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
grant select, insert on bank_line to schoomano_app;
grant update (matched_kind, matched_id, matched_by, matched_at) on bank_line to schoomano_app;
