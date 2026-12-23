-- B158 term weighting. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);
set local role schoomano_app;
-- TW1: weights per programme and year never pass 100; changing one counts the others only.
do $$ declare t uuid := '10000000-0000-4000-8000-000000000001'; me uuid := '13000000-0000-4000-8000-000000000001';
  a uuid; b uuid; prog uuid; yr uuid; n int;
begin
  select id, programme_id, academic_year_id into a, prog, yr from academic_term order by starts_on limit 1;
  select count(*) into n from academic_term where programme_id = prog and academic_year_id = yr;
  if n < 2 then raise notice 'TW1 skipped: the seed has one term'; return; end if;
  select id into b from academic_term where programme_id = prog and academic_year_id = yr and id <> a limit 1;
  insert into term_weight (tenant_id, term_id, weight_percent, set_by) values (t, a, 40, me);
  begin insert into term_weight (tenant_id, term_id, weight_percent, set_by) values (t, b, 61, me); raise exception 'TW1 failed: over 100'; exception when check_violation then null; end;
  insert into term_weight (tenant_id, term_id, weight_percent, set_by) values (t, b, 60, me);
  update term_weight set weight_percent = 30 where term_id = a;
  begin update term_weight set weight_percent = 41 where term_id = a; raise exception 'TW1 failed: update over 100'; exception when check_violation then null; end;
  begin insert into term_weight (tenant_id, term_id, weight_percent, set_by) values (t, a, 0, me); raise exception 'TW1 failed: zero'; exception when check_violation or unique_violation then null; end;
  raise notice 'TW1 pass';
end $$;
rollback;
\echo term_weight_test OK
