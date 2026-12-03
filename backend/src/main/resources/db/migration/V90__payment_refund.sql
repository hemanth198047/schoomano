-- B123: refunds. A refund records money the school handed back against one payment. It is never edited or removed, the refunds
-- of a payment never add up to more than it, and the invoice balance follows (paid = payments taken - money handed back).
-- A payment that was held as needs-refund is settled the same way, without touching the invoice.
create table payment_refund (
  id           uuid primary key default gen_random_uuid(),
  tenant_id    uuid not null references tenant(id),
  payment_id   uuid not null,
  invoice_id   uuid not null,
  amount_paise bigint not null check (amount_paise > 0),
  method       text not null check (method in ('CASH','CHEQUE','BANK_TRANSFER','UPI_OFFICE','ORIGINAL_METHOD')),
  reference    text check (reference is null or char_length(reference) <= 100),
  reason       text not null check (char_length(btrim(reason)) between 3 and 200),
  refunded_by  uuid not null,
  created_at   timestamptz not null default now(),
  unique (tenant_id, id),
  foreign key (tenant_id, payment_id) references payment(tenant_id, id),
  foreign key (tenant_id, invoice_id) references invoice(tenant_id, id),
  foreign key (tenant_id, refunded_by) references person(tenant_id, id),
  check (method not in ('CHEQUE','BANK_TRANSFER') or (reference is not null and btrim(reference) <> ''))
);
create index payment_refund_by_payment on payment_refund (tenant_id, payment_id);
create index payment_refund_by_invoice on payment_refund (tenant_id, invoice_id);
alter table payment_refund enable row level security;
alter table payment_refund force row level security;
create policy tenant_isolation on payment_refund using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
grant select, insert on payment_refund to schoomano_app;

create function payment_refund_guard() returns trigger language plpgsql security definer set search_path = public as $$
declare p payment%rowtype; already bigint;
begin
  if tg_op <> 'INSERT' then raise exception 'refunds are kept as recorded' using errcode = 'check_violation'; end if;
  select * into p from payment where tenant_id = new.tenant_id and id = new.payment_id for update;
  if p.status not in ('SUCCEEDED','NEEDS_REFUND') then raise exception 'only money that was taken can be refunded' using errcode = 'check_violation'; end if;
  if p.invoice_id <> new.invoice_id then raise exception 'the refund names another invoice' using errcode = 'check_violation'; end if;
  select coalesce(sum(amount_paise), 0) into already from payment_refund where payment_id = new.payment_id;
  if already + new.amount_paise > p.amount_paise then raise exception 'refunds would exceed the payment' using errcode = 'check_violation'; end if;
  return new;
end $$;
create trigger payment_refund_guard before insert or update or delete on payment_refund for each row execute function payment_refund_guard();

-- Paid on an invoice is what succeeded minus what was handed back.
create or replace function payment_apply() returns trigger language plpgsql security definer set search_path = public as $$
declare inv invoice%rowtype; s bigint;
begin
  if new.status <> 'SUCCEEDED' then
    return null;
  end if;
  select * into inv from invoice where id = new.invoice_id for update;
  select coalesce(sum(amount_paise), 0) - coalesce((select sum(r.amount_paise) from payment_refund r where r.invoice_id = new.invoice_id
           and exists (select 1 from payment q where q.id = r.payment_id and q.status = 'SUCCEEDED')), 0)
    into s from payment where invoice_id = new.invoice_id and status = 'SUCCEEDED';
  if s > inv.total_paise then
    raise exception 'the payment would exceed the invoice' using errcode = 'check_violation';
  end if;
  perform set_config('app.fee_internal', '1', true);
  update invoice set paid_paise = s,
         status = case when s = total_paise then 'PAID' when s > 0 then 'PARTIALLY_PAID' else 'ISSUED' end
   where id = inv.id;
  perform set_config('app.fee_internal', '', true);
  return null;
end $$;

create function payment_refund_apply() returns trigger language plpgsql security definer set search_path = public as $$
declare inv invoice%rowtype; s bigint; pst text;
begin
  select status into pst from payment where id = new.payment_id;
  if pst <> 'SUCCEEDED' then return null; end if;
  select * into inv from invoice where id = new.invoice_id for update;
  select coalesce(sum(amount_paise), 0) - coalesce((select sum(r.amount_paise) from payment_refund r where r.invoice_id = new.invoice_id
           and exists (select 1 from payment q where q.id = r.payment_id and q.status = 'SUCCEEDED')), 0)
    into s from payment where invoice_id = new.invoice_id and status = 'SUCCEEDED';
  perform set_config('app.fee_internal', '1', true);
  update invoice set paid_paise = s,
         status = case when inv.status = 'CANCELLED' then 'CANCELLED' when s = total_paise then 'PAID' when s > 0 then 'PARTIALLY_PAID' else 'ISSUED' end
   where id = inv.id;
  perform set_config('app.fee_internal', '', true);
  return null;
end $$;
create trigger payment_refund_apply after insert on payment_refund for each row execute function payment_refund_apply();
