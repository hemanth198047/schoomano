-- B71 expiry of stale online payments (M14). An online payment the provider never completed used to stay PENDING for
-- ever. After a day it becomes EXPIRED. EXPIRED is not a dead end: if the provider later reports that the money did
-- arrive, it is applied like any other success (or held as needs-refund when the invoice cannot take it). A late
-- "failed" report changes nothing.
alter table payment drop constraint payment_status_check;
alter table payment add constraint payment_status_check
  check (status in ('PENDING','SUCCEEDED','FAILED','NEEDS_REFUND','EXPIRED'));

create or replace function payment_guard() returns trigger language plpgsql as $$
declare inv invoice%rowtype;
begin
  if tg_op = 'INSERT' then
    select * into inv from invoice where id = new.invoice_id;
    if inv.status = 'CANCELLED' then
      raise exception 'the invoice is cancelled' using errcode = 'check_violation';
    end if;
    if new.status not in ('PENDING', 'SUCCEEDED') then
      raise exception 'a payment starts pending or succeeded' using errcode = 'check_violation';
    end if;
  else
    if old.status not in ('PENDING', 'EXPIRED') then
      raise exception 'a completed payment cannot change' using errcode = 'check_violation';
    end if;
    if old.status = 'EXPIRED' and new.status not in ('EXPIRED', 'SUCCEEDED', 'NEEDS_REFUND') then
      raise exception 'an expired payment can only be settled by the provider reporting the money' using errcode = 'check_violation';
    end if;
    if new.amount_paise <> old.amount_paise or new.invoice_id <> old.invoice_id or new.method <> old.method then
      raise exception 'payment details cannot change' using errcode = 'check_violation';
    end if;
  end if;
  return new;
end $$;

create or replace function fee_apply_gateway_event(p_provider text, p_event text, p_order text, p_payment text, p_amount bigint, p_status text)
  returns text language plpgsql security definer set search_path = public as $$
declare pay payment%rowtype; v_out text; ev uuid;
begin
  insert into gateway_event (provider, event_id, order_id, payment_ref, amount_paise, claimed_status, outcome)
  values (p_provider, p_event, p_order, p_payment, p_amount, p_status, 'RECEIVED')
  on conflict (provider, event_id) do nothing returning id into ev;
  if ev is null then
    return 'DUPLICATE';
  end if;
  select * into pay from payment where gateway_order_id = p_order for update;
  if not found then
    v_out := 'UNKNOWN_ORDER';
  else
    update gateway_event set tenant_id = pay.tenant_id where id = ev;
    if pay.status not in ('PENDING', 'EXPIRED') then
      v_out := 'IGNORED';
    elsif p_status = 'FAILED' then
      if pay.status = 'PENDING' then
        update payment set status = 'FAILED', completed_at = now() where id = pay.id;
        v_out := 'FAILED_RECORDED';
      else
        v_out := 'IGNORED';
      end if;
    elsif p_status = 'SUCCEEDED' and p_amount is distinct from pay.amount_paise then
      v_out := 'AMOUNT_MISMATCH';
    elsif p_status = 'SUCCEEDED' then
      begin
        update payment set status = 'SUCCEEDED', completed_at = now(), gateway_payment_id = p_payment where id = pay.id;
        v_out := 'APPLIED';
      exception when check_violation then
        update payment set status = 'NEEDS_REFUND', completed_at = now(), gateway_payment_id = p_payment where id = pay.id;
        v_out := 'OVERPAYMENT';
      end;
    else
      v_out := 'IGNORED';
    end if;
  end if;
  update gateway_event set outcome = v_out where id = ev;
  return v_out;
end $$;

-- Marks online payments still pending after p_hours as expired. Across all schools. Returns how many.
create function fee_expire_stale_payments(p_hours integer) returns integer
  language plpgsql security definer set search_path = public as $$
declare n integer;
begin
  if p_hours < 1 then
    raise exception 'expiry must be at least one hour' using errcode = 'check_violation';
  end if;
  update payment set status = 'EXPIRED', completed_at = now()
   where method = 'GATEWAY' and status = 'PENDING' and created_at < now() - make_interval(hours => p_hours);
  get diagnostics n = row_count;
  return n;
end $$;
revoke all on function fee_expire_stale_payments(integer) from public;
grant execute on function fee_expire_stale_payments(integer) to schoomano_app;
