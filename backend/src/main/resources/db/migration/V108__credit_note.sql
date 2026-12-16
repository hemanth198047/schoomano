-- B145 / M14 credit notes. A credit note lowers what is owed on an issued invoice (a fee waived or a line charged by mistake) without
-- touching the invoice's lines. It can be raised on a live invoice (not cancelled, not already paid in full), never more than what is
-- still unpaid, and never so as to leave an unpaid invoice at nothing (cancel it instead). Credit notes are never edited or removed.
-- The invoice total falls by the credit and its status follows: an invoice whose credits meet what was paid becomes PAID.
create table credit_note (
  id           uuid primary key default gen_random_uuid(),
  tenant_id    uuid not null references tenant(id),
  invoice_id   uuid not null,
  number       text not null,
  amount_paise bigint not null check (amount_paise > 0),
  reason       text not null check (char_length(btrim(reason)) between 5 and 200),
  created_by   uuid not null,
  created_at   timestamptz not null default now(),
  unique (tenant_id, id),
  unique (tenant_id, number),
  foreign key (tenant_id, invoice_id) references invoice(tenant_id, id),
  foreign key (tenant_id, created_by) references person(tenant_id, id)
);
create index credit_note_invoice_idx on credit_note (tenant_id, invoice_id);
alter table credit_note enable row level security;
alter table credit_note force row level security;
create policy tenant_isolation on credit_note using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
grant select, insert on credit_note to schoomano_app;

-- The invoice's total may now change, but only through a credit note.
create or replace function invoice_update_guard() returns trigger language plpgsql as $$
begin
  if new.student_person_id <> old.student_person_id or new.number <> old.number
     or new.academic_year_id <> old.academic_year_id or new.campus_id <> old.campus_id or new.due_on <> old.due_on then
    raise exception 'an issued invoice cannot be edited' using errcode = 'check_violation';
  end if;
  if new.total_paise <> old.total_paise and coalesce(current_setting('app.credit_internal', true), '') <> '1' then
    raise exception 'an issued invoice changes only through a credit note' using errcode = 'check_violation';
  end if;
  if (new.paid_paise <> old.paid_paise or (new.status <> old.status and new.status <> 'CANCELLED'))
     and coalesce(current_setting('app.fee_internal', true), '') <> '1' then
    raise exception 'paid amount and status follow the payments' using errcode = 'check_violation';
  end if;
  if new.status = 'CANCELLED' and old.status <> 'CANCELLED' then
    if old.status <> 'ISSUED' or old.paid_paise <> 0 then
      raise exception 'only an unpaid invoice can be cancelled' using errcode = 'check_violation';
    end if;
    if new.cancel_reason is null or length(new.cancel_reason) < 3 then
      raise exception 'a reason is required to cancel' using errcode = 'check_violation';
    end if;
  elsif old.status = 'CANCELLED' then
    raise exception 'a cancelled invoice is final' using errcode = 'check_violation';
  end if;
  return new;
end $$;

create function credit_note_guard() returns trigger language plpgsql security definer set search_path = public as $$
declare inv invoice%rowtype; n integer;
begin
  if tg_op <> 'INSERT' then raise exception 'credit notes are kept as recorded' using errcode = 'check_violation'; end if;
  select * into inv from invoice where tenant_id = new.tenant_id and id = new.invoice_id for update;
  if inv.status not in ('ISSUED', 'PARTIALLY_PAID') then
    raise exception 'a credit note needs an invoice that is open' using errcode = 'check_violation'; end if;
  if new.amount_paise > inv.total_paise - inv.paid_paise then
    raise exception 'the credit is more than is still unpaid' using errcode = 'check_violation'; end if;
  if new.amount_paise = inv.total_paise then
    raise exception 'the credit would clear the whole invoice; cancel it instead' using errcode = 'check_violation'; end if;
  select count(*) + 1 into n from credit_note where invoice_id = new.invoice_id;
  new.number := inv.number || '/C' || n;
  return new;
end $$;
create trigger credit_note_guard before insert or update or delete on credit_note for each row execute function credit_note_guard();

create function credit_note_apply() returns trigger language plpgsql security definer set search_path = public as $$
declare inv invoice%rowtype; t bigint;
begin
  select * into inv from invoice where id = new.invoice_id for update;
  t := inv.total_paise - new.amount_paise;
  perform set_config('app.credit_internal', '1', true);
  perform set_config('app.fee_internal', '1', true);
  update invoice set total_paise = t,
         status = case when paid_paise = t then 'PAID' when paid_paise > 0 then 'PARTIALLY_PAID' else 'ISSUED' end
   where id = inv.id;
  perform set_config('app.credit_internal', '', true);
  perform set_config('app.fee_internal', '', true);
  return null;
end $$;
create trigger credit_note_apply after insert on credit_note for each row execute function credit_note_apply();
