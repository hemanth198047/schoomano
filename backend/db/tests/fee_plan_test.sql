-- B111 fee plans per grade. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
insert into fee_head (id, tenant_id, campus_id, code, name) values
  ('1f100000-0000-4000-8000-000000000001', '10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'TUI-P', 'Tuition plan'),
  ('1f100000-0000-4000-8000-000000000002', '10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000002', 'TUI-O', 'Other campus tuition'),
  ('1f100000-0000-4000-8000-000000000003', '10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'OLD-P', 'Retired head');
update fee_head set status = 'RETIRED' where id = '1f100000-0000-4000-8000-000000000003';
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);

-- FP1: a plan line is one amount per head per grade per year, in real money, for a head in use at the grade's own campus.
do $$ declare yr uuid; gr uuid; begin
  select y.id, g.id into yr, gr from academic_year y join programme p on p.campus_id = y.campus_id and p.tenant_id = y.tenant_id
    join grade_level g on g.programme_id = p.id and g.tenant_id = p.tenant_id
   where y.campus_id = '12000000-0000-4000-8000-000000000001' order by g.ordinal limit 1;
  insert into fee_plan_line (tenant_id, academic_year_id, grade_level_id, fee_head_id, amount_paise, created_by) values
    ('10000000-0000-4000-8000-000000000001', yr, gr, '1f100000-0000-4000-8000-000000000001', 4500000, '13000000-0000-4000-8000-000000000001');
  begin insert into fee_plan_line (tenant_id, academic_year_id, grade_level_id, fee_head_id, amount_paise, created_by) values
    ('10000000-0000-4000-8000-000000000001', yr, gr, '1f100000-0000-4000-8000-000000000001', 100, '13000000-0000-4000-8000-000000000001');
    raise exception 'FP1 failed: head listed twice for a grade';
  exception when unique_violation then null; end;
  begin insert into fee_plan_line (tenant_id, academic_year_id, grade_level_id, fee_head_id, amount_paise, created_by) values
    ('10000000-0000-4000-8000-000000000001', yr, gr, '1f100000-0000-4000-8000-000000000002', 100, '13000000-0000-4000-8000-000000000001');
    raise exception 'FP1 failed: head of another campus';
  exception when check_violation then null; end;
  begin insert into fee_plan_line (tenant_id, academic_year_id, grade_level_id, fee_head_id, amount_paise, created_by) values
    ('10000000-0000-4000-8000-000000000001', yr, gr, '1f100000-0000-4000-8000-000000000003', 100, '13000000-0000-4000-8000-000000000001');
    raise exception 'FP1 failed: retired head';
  exception when check_violation then null; end;
  begin delete from fee_plan_line where grade_level_id = gr;
  exception when others then raise exception 'FP1 failed: a plan could not be replaced'; end;
  begin insert into fee_plan_line (tenant_id, academic_year_id, grade_level_id, fee_head_id, amount_paise, created_by) values
    ('10000000-0000-4000-8000-000000000001', yr, gr, '1f100000-0000-4000-8000-000000000001', 0, '13000000-0000-4000-8000-000000000001');
    raise exception 'FP1 failed: zero amount';
  exception when check_violation then null; end;
  raise notice 'FP1 pass: plan lines keep to one campus and real amounts';
end $$;
rollback;
