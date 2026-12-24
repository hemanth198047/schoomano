-- B209: no child is served a meal with an allergen they avoid; servings and menus are kept. Owner run; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);
do $$
declare m uuid; m2 uuid;
begin
  insert into meal_menu (tenant_id, campus_id, menu_date, meal, dishes, allergens, created_by)
  values ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', current_date, 'LUNCH', 'Rice and peanut chutney', array['PEANUT'], '13000000-0000-4000-8000-000000000010') returning id into m;
  insert into meal_menu (tenant_id, campus_id, menu_date, meal, dishes, allergens, created_by)
  values ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', current_date, 'SNACK', 'Fruit', '{}', '13000000-0000-4000-8000-000000000010') returning id into m2;
  begin insert into meal_menu (tenant_id, campus_id, menu_date, meal, dishes, allergens, created_by)
    values ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', current_date, 'LUNCH', 'Again', '{}', '13000000-0000-4000-8000-000000000010');
    raise exception 'F1 failed';
  exception when unique_violation then null; end;
  begin insert into meal_menu (tenant_id, campus_id, menu_date, meal, dishes, allergens, created_by)
    values ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', current_date, 'DINNER', 'Odd', array['LEAD'], '13000000-0000-4000-8000-000000000010');
    raise exception 'F1 failed: unknown allergen';
  exception when check_violation then null; end;
  raise notice 'F1 pass: one menu per day and meal, known allergens only';
  insert into student_meal_need (tenant_id, student_person_id, avoid, updated_by)
  values ('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000020', array['PEANUT','EGG'], '13000000-0000-4000-8000-000000000010');
  begin insert into meal_serving (tenant_id, menu_id, student_person_id, served_by)
    values ('10000000-0000-4000-8000-000000000001', m, '13000000-0000-4000-8000-000000000020', '13000000-0000-4000-8000-000000000010');
    raise exception 'F2 failed: served an allergen';
  exception when check_violation then if sqlerrm not like '%allergen clash%' then raise; end if; end;
  raise notice 'F2 pass: a child is not served an allergen they avoid';
  insert into meal_serving (tenant_id, menu_id, student_person_id, served_by)
  values ('10000000-0000-4000-8000-000000000001', m2, '13000000-0000-4000-8000-000000000020', '13000000-0000-4000-8000-000000000010');
  begin insert into meal_serving (tenant_id, menu_id, student_person_id, served_by)
    values ('10000000-0000-4000-8000-000000000001', m2, '13000000-0000-4000-8000-000000000021', '13000000-0000-4000-8000-000000000010');
    raise exception 'F3 failed: other campus';
  exception when check_violation then if sqlerrm not like '%not enrolled%' then raise; end if; end;
  raise notice 'F3 pass: only children of the campus are served';
  begin update meal_menu set allergens = '{}' where id = m2; update meal_menu set allergens = '{}' where id = m2; end;
  insert into meal_serving (tenant_id, menu_id, student_person_id, served_by)
  select '10000000-0000-4000-8000-000000000001', m, '13000000-0000-4000-8000-000000000020', '13000000-0000-4000-8000-000000000010' where false;
  begin delete from meal_serving; raise exception 'F4 failed';
  exception when check_violation or insufficient_privilege then null; end;
  begin delete from meal_menu; raise exception 'F4 failed';
  exception when check_violation or insufficient_privilege then null; end;
  raise notice 'F4 pass: servings and menus are kept';
end $$;
rollback;
