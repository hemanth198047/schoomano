-- B74 tell the guardians about an infirmary visit (M12). The notice says only that the child visited the nurse and
-- what happened next (back to class, sent home, referred). The complaint and anything else in the health record
-- never leave the restricted partition. The text message does not name the child.
alter table notice drop constraint notice_kind_check;
alter table notice add constraint notice_kind_check
  check (kind in ('ANNOUNCEMENT','ATTENDANCE','SUBSTITUTION','APPROVAL','VISITOR','SECURITY','OPERATIONS','HEALTH'));

create function health_notify_guardians(p_visit uuid) returns integer
  language plpgsql security definer set search_path = public as $$
declare t uuid := app_current_tenant(); v health_visit%rowtype; stu person%rowtype; campus uuid; nid uuid; g record; total integer := 0;
        what text;
begin
  if t is null then raise exception 'no school selected' using errcode = 'check_violation'; end if;
  select * into v from health_visit where id = p_visit and tenant_id = t;
  if not found then raise exception 'visit not found' using errcode = 'check_violation'; end if;
  select * into stu from person where id = v.student_person_id and tenant_id = t;
  select e.campus_id into campus from student_enrollment e where e.student_person_id = stu.id and e.status = 'ENROLLED' limit 1;
  if campus is null then return 0; end if;
  what := case v.outcome
    when 'RETURNED_TO_CLASS' then 'and went back to class.'
    when 'SENT_HOME' then 'and is being sent home.'
    when 'REFERRED' then 'and was referred for further care. The school will be in touch.'
    else 'The school will be in touch if needed.' end;
  if not exists (select 1 from notice_audience(t, null, null, stu.id, false)) then return 0; end if;
  insert into notice (tenant_id, campus_id, kind, title, body, sms_text, created_by)
  values (t, campus, 'HEALTH', 'Visit to the school nurse',
          stu.given_name || ' visited the school nurse on ' || to_char(v.visited_at at time zone 'Asia/Kolkata', 'DD Mon YYYY') || ' ' || what,
          'Schoomano: a message about your child is waiting for you in the app.', v.recorded_by)
  returning id into nid;
  for g in select * from notice_audience(t, null, null, stu.id, false) loop
    perform notice_deliver(t, nid, g.guardian_id, g.student_id);
    total := total + 1;
  end loop;
  return total;
end $$;
revoke all on function health_notify_guardians(uuid) from public;
grant execute on function health_notify_guardians(uuid) to schoomano_app;
