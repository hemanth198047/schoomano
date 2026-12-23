-- B173 quotes on a purchase request. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
create temp table t (req uuid, v1 uuid, v2 uuid, q1 uuid, q2 uuid);
grant all on t to schoomano_app;
do $$ declare r uuid; a uuid; b uuid; bud uuid; begin
  insert into budget (tenant_id, campus_id, academic_year_id, category, amount_paise) values ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', '15000000-0000-4000-8000-000000000001', 'ZZ quotes', 5000000) returning id into bud;
  insert into vendor (tenant_id, campus_id, name) select tenant_id, campus_id, 'ZZ Vendor A' from budget where id = bud returning id into a;
  insert into vendor (tenant_id, campus_id, name) select tenant_id, campus_id, 'ZZ Vendor B' from budget where id = bud returning id into b;
  insert into vendor (tenant_id, campus_id, name) select tenant_id, campus_id, 'ZZ Vendor C' from budget where id = bud;
  insert into purchase_request (tenant_id, campus_id, academic_year_id, budget_id, title, amount_paise, requested_by)
    select tenant_id, campus_id, academic_year_id, id, 'ZZ quotes', 100000, '13000000-0000-4000-8000-000000000001' from budget where id = bud returning id into r;
  insert into t values (r, a, b, null, null);
end $$;
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);

-- PQ1: quotes are added while waiting, one per vendor; nothing is chosen on entry.
do $$ declare x t%rowtype; begin
  select * into x from t;
  insert into purchase_quote (tenant_id, request_id, vendor_id, amount_paise, created_by) values ('10000000-0000-4000-8000-000000000001', x.req, x.v1, 120000, '13000000-0000-4000-8000-000000000001') returning id into x.q1;
  insert into purchase_quote (tenant_id, request_id, vendor_id, amount_paise, created_by) values ('10000000-0000-4000-8000-000000000001', x.req, x.v2, 95000, '13000000-0000-4000-8000-000000000001') returning id into x.q2;
  update t set q1 = x.q1, q2 = x.q2;
  begin insert into purchase_quote (tenant_id, request_id, vendor_id, amount_paise, created_by) values ('10000000-0000-4000-8000-000000000001', x.req, x.v1, 1000, '13000000-0000-4000-8000-000000000001');
    raise exception 'PQ1 failed: second quote from one vendor';
  exception when unique_violation then null; end;
  begin insert into purchase_quote (tenant_id, request_id, vendor_id, amount_paise, chosen, chosen_by, chosen_at, created_by) select '10000000-0000-4000-8000-000000000001', x.req, v.id, 5, true, '13000000-0000-4000-8000-000000000001', now(), '13000000-0000-4000-8000-000000000001' from vendor v where v.id not in (x.v1, x.v2) limit 1;
    raise exception 'PQ1 failed: chosen on entry';
  exception when check_violation then null; end;
  raise notice 'PQ1 pass: quotes entered';
end $$;

-- PQ2: the dearer quote needs a reason; the cheapest does not; only one is chosen; chosen cannot be removed or edited.
do $$ declare x t%rowtype; begin
  select * into x from t;
  begin update purchase_quote set chosen = true, chosen_by = '13000000-0000-4000-8000-000000000001', chosen_at = now() where id = x.q1;
    raise exception 'PQ2 failed: dearer quote chosen without a reason';
  exception when check_violation then null; end;
  update purchase_quote set chosen = true, chosen_reason = 'Faster delivery before term', chosen_by = '13000000-0000-4000-8000-000000000001', chosen_at = now() where id = x.q1;
  begin update purchase_quote set chosen = true, chosen_by = '13000000-0000-4000-8000-000000000001', chosen_at = now() where id = x.q2;
    raise exception 'PQ2 failed: two chosen';
  exception when unique_violation then null; end;
  begin delete from purchase_quote where id = x.q1; raise exception 'PQ2 failed: chosen removed';
  exception when check_violation then null; end;
  begin update purchase_quote set amount_paise = 1 where id = x.q2; raise exception 'PQ2 failed: edited';
  exception when insufficient_privilege then null; end;
  delete from purchase_quote where id = x.q2;
  raise notice 'PQ2 pass: choosing needs a reason unless cheapest';
end $$;

-- PQ3: nothing changes once the request is decided.
do $$ declare x t%rowtype; begin
  select * into x from t;
  reset role;
  alter table purchase_request disable trigger purchase_request_check;
  alter table purchase_request disable trigger purchase_request_workflow;
  update purchase_request set status = 'CANCELLED' where id = x.req;
  set local role schoomano_app;
  perform set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);
  begin insert into purchase_quote (tenant_id, request_id, vendor_id, amount_paise, created_by) values ('10000000-0000-4000-8000-000000000001', x.req, x.v2, 5000, '13000000-0000-4000-8000-000000000001');
    raise exception 'PQ3 failed: quote added after decision';
  exception when check_violation then null; end;
  raise notice 'PQ3 pass: decided requests keep their quotes';
end $$;
rollback;
