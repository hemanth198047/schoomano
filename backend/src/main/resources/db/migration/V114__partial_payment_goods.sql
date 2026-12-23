-- B152 / M15 partial payments and goods received.
--  * A purchase request can be paid in several payments. Each needs the request to be approved and the payments together never to exceed its
--    amount; the request becomes PAID only when they add up exactly. (The earlier rule allowed one payment only.)
--  * Goods received: staff record what has arrived against an approved or paid request, as a value in paise with a note. The receipts together
--    never exceed the request, are never in the future, and are permanent. The screen shows received against paid.
alter table vendor_payment drop constraint vendor_payment_tenant_id_request_id_key;

create or replace function purchase_guard() returns trigger language plpgsql as $$
declare b budget%rowtype; committed bigint;
begin
  if tg_op = 'DELETE' then raise exception 'purchase requests are permanent' using errcode = 'check_violation'; end if;
  if tg_op = 'INSERT' then
    select * into b from budget where tenant_id = new.tenant_id and id = new.budget_id;
    if b.campus_id <> new.campus_id or b.academic_year_id <> new.academic_year_id then
      raise exception 'the budget belongs to a different campus or year' using errcode = 'check_violation';
    end if;
    return new;
  end if;
  if (new.amount_paise, new.budget_id, new.vendor_id, new.title, new.requested_by, new.campus_id)
     is distinct from (old.amount_paise, old.budget_id, old.vendor_id, old.title, old.requested_by, old.campus_id) then
    raise exception 'a purchase request cannot be edited after it is raised' using errcode = 'check_violation';
  end if;
  if new.status = old.status then return new; end if;
  if not ((old.status = 'SUBMITTED' and new.status in ('APPROVED','REJECTED','CANCELLED')) or (old.status = 'APPROVED' and new.status = 'PAID')) then
    raise exception 'cannot move a request from % to %', old.status, new.status using errcode = 'check_violation';
  end if;
  if new.status = 'PAID' and (select coalesce(sum(p.amount_paise), 0) from vendor_payment p where p.tenant_id = new.tenant_id and p.request_id = new.id) <> new.amount_paise then
    raise exception 'a request is paid once the payments add up to its amount' using errcode = 'check_violation';
  end if;
  if new.status = 'APPROVED' then
    if new.decided_by is null or new.decided_by = new.requested_by then
      raise exception 'a request must be approved by someone other than the requester' using errcode = 'check_violation';
    end if;
    select * into b from budget where tenant_id = new.tenant_id and id = new.budget_id for update;
    select coalesce(sum(amount_paise), 0) into committed from purchase_request
     where tenant_id = new.tenant_id and budget_id = new.budget_id and status in ('APPROVED','PAID') and id <> new.id;
    if committed + new.amount_paise > b.amount_paise then
      raise exception 'over budget' using errcode = 'check_violation';
    end if;
  end if;
  new.updated_at := now();
  return new;
end $$;

create or replace function procurement_append_only() returns trigger language plpgsql as $$
begin
  if tg_op <> 'INSERT' then raise exception '% rows are permanent', tg_table_name using errcode = 'check_violation'; end if;
  if tg_table_name = 'vendor_payment' then
    if not exists (select 1 from purchase_request r where r.tenant_id = new.tenant_id and r.id = new.request_id
                      and r.status = 'APPROVED'
                      and new.amount_paise + (select coalesce(sum(p.amount_paise), 0) from vendor_payment p
                                               where p.tenant_id = new.tenant_id and p.request_id = new.request_id) <= r.amount_paise) then
      raise exception 'a payment needs an approved request and the payments cannot exceed its amount' using errcode = 'check_violation';
    end if;
  end if;
  return new;
end $$;

create table goods_receipt (
  id           uuid primary key default gen_random_uuid(),
  tenant_id    uuid not null references tenant(id),
  request_id   uuid not null,
  value_paise  bigint not null check (value_paise > 0),
  received_on  date not null,
  note         text not null check (char_length(btrim(note)) between 3 and 300),
  received_by  uuid not null,
  recorded_at  timestamptz not null default now(),
  foreign key (tenant_id, request_id) references purchase_request(tenant_id, id),
  foreign key (tenant_id, received_by) references person(tenant_id, id)
);
create index goods_receipt_by_request on goods_receipt (tenant_id, request_id, received_on);

create function goods_receipt_guard() returns trigger language plpgsql as $$
declare r purchase_request%rowtype;
begin
  if tg_op <> 'INSERT' then raise exception 'goods receipts are permanent' using errcode = 'check_violation'; end if;
  select * into r from purchase_request where tenant_id = new.tenant_id and id = new.request_id for update;
  if r.status not in ('APPROVED', 'PAID') then
    raise exception 'goods can only be received against an approved request' using errcode = 'check_violation';
  end if;
  if new.received_on > (now() at time zone 'Asia/Kolkata')::date then
    raise exception 'goods cannot be received on a future day' using errcode = 'check_violation';
  end if;
  if new.value_paise + (select coalesce(sum(g.value_paise), 0) from goods_receipt g where g.tenant_id = new.tenant_id and g.request_id = new.request_id) > r.amount_paise then
    raise exception 'the goods received cannot be worth more than the request' using errcode = 'check_violation';
  end if;
  return new;
end $$;
create trigger goods_receipt_guard before insert or update or delete on goods_receipt
  for each row execute function goods_receipt_guard();

alter table goods_receipt enable row level security;
alter table goods_receipt force row level security;
create policy tenant_isolation on goods_receipt using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
grant select, insert on goods_receipt to schoomano_app;
