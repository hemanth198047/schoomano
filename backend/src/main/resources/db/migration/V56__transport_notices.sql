-- B77 / M17: guardians are told in the app when their child boards or gets off the school bus (the events were already
-- recorded and put in the outbox, but nothing turned them into notices). No text message is sent for these.
alter table notice drop constraint notice_kind_check;
alter table notice add constraint notice_kind_check
  check (kind in ('ANNOUNCEMENT','ATTENDANCE','SUBSTITUTION','APPROVAL','VISITOR','SECURITY','OPERATIONS','HEALTH','TRANSPORT'));

create or replace function notice_process_outbox(p_limit integer) returns integer
  language plpgsql security definer set search_path = public as $$
declare ev outbox_event%rowtype; done integer := 0; nid uuid; g record; stu person%rowtype; campus uuid; sub record; at_time timestamptz; went text;
begin
  for ev in select * from outbox_event
             where published_at is null and attempts < 5
             order by occurred_at limit p_limit for update skip locked
  loop
    begin
      if ev.event_type = 'attendance.absent' then
        select * into stu from person where id = (ev.payload->>'studentId')::uuid and tenant_id = ev.tenant_id;
        select e.campus_id into campus from student_enrollment e
         where e.student_person_id = stu.id and e.status = 'ENROLLED' limit 1;
        if stu.id is not null and campus is not null and exists (
             select 1 from notice_audience(ev.tenant_id, null, null, stu.id, true)) then
          insert into notice (tenant_id, campus_id, class_section_id, kind, title, body, sms_text, source_event)
          values (ev.tenant_id, campus, (ev.payload->>'sectionId')::uuid, 'ATTENDANCE', 'Attendance update',
                  stu.given_name || ' was marked absent on ' || to_char((ev.payload->>'date')::date, 'DD Mon YYYY') || '.',
                  'Schoomano: an attendance update is waiting for you in the app.', ev.id)
          on conflict do nothing returning id into nid;
          if nid is not null then
            for g in select * from notice_audience(ev.tenant_id, null, null, stu.id, true) loop
              perform notice_deliver(ev.tenant_id, nid, g.guardian_id, g.student_id);
            end loop;
          end if;
        end if;
      elsif ev.event_type = 'timetable.substitution_created' then
        select x.substitute_person_id as who, x.on_date, sub2.name as subject, g2.name || ' ' || s.code as section,
               p.label as period, y.campus_id
          into sub
          from substitution x
          join timetable_entry te on te.id = x.timetable_entry_id
          join subject sub2 on sub2.id = te.subject_id
          join class_section s on s.id = te.class_section_id
          join grade_level g2 on g2.id = s.grade_level_id
          join period p on p.id = te.period_id
          join academic_year y on y.id = te.academic_year_id
         where x.id = (ev.payload->>'substitutionId')::uuid and x.tenant_id = ev.tenant_id;
        if sub.who is not null then
          insert into notice (tenant_id, campus_id, kind, title, body, sms_text, source_event)
          values (ev.tenant_id, sub.campus_id, 'SUBSTITUTION', 'You are covering a class',
                  'Please cover ' || sub.subject || ' for ' || sub.section || ' in ' || sub.period || ' on ' ||
                  to_char(sub.on_date, 'DD Mon YYYY') || '.',
                  'Schoomano: you have been asked to cover a class. Open the app for details.', ev.id)
          on conflict do nothing returning id into nid;
          if nid is not null then
            perform notice_deliver(ev.tenant_id, nid, sub.who, null);
          end if;
        end if;
      elsif ev.event_type in ('transport.boarded', 'transport.alighted') then
        -- In the app only: a text message for every trip of every child would be noise and cost.
        select * into stu from person where id = ev.aggregate_id::uuid and tenant_id = ev.tenant_id;
        select e.campus_id into campus from student_enrollment e
         where e.student_person_id = stu.id and e.status = 'ENROLLED' limit 1;
        select b.recorded_at into at_time from boarding_event b
         where b.tenant_id = ev.tenant_id and b.route_id = (ev.payload->>'routeId')::uuid and b.student_person_id = stu.id
           and b.trip_date = (ev.payload->>'tripDate')::date and b.trip = ev.payload->>'trip'
           and b.event = case when ev.event_type = 'transport.boarded' then 'BOARDED' else 'ALIGHTED' end;
        if stu.id is not null and campus is not null and at_time is not null
           and exists (select 1 from notice_audience(ev.tenant_id, null, null, stu.id, false)) then
          went := case when ev.event_type = 'transport.boarded' then ' got on the bus' else ' got off the bus' end;
          insert into notice (tenant_id, campus_id, kind, title, body, sms_text, source_event)
          values (ev.tenant_id, campus, 'TRANSPORT',
                  case when ev.event_type = 'transport.boarded' then 'Boarded the bus' else 'Got off the bus' end,
                  stu.given_name || went || ' (' || lower(ev.payload->>'trip') || ' trip) at '
                    || to_char(at_time at time zone 'Asia/Kolkata', 'HH24:MI') || ' on '
                    || to_char((ev.payload->>'tripDate')::date, 'DD Mon YYYY') || '.',
                  'Schoomano: a transport update is waiting for you in the app.', ev.id)
          on conflict do nothing returning id into nid;
          if nid is not null then
            for g in select * from notice_audience(ev.tenant_id, null, null, stu.id, false) loop
              insert into notice_delivery (tenant_id, notice_id, recipient_person_id, student_person_id, channel, status, sent_at)
              values (ev.tenant_id, nid, g.guardian_id, g.student_id, 'IN_APP', 'SENT', now())
              on conflict do nothing;
            end loop;
          end if;
        end if;
      end if;
      update outbox_event set published_at = now() where id = ev.id;
      done := done + 1;
    exception when others then
      update outbox_event set attempts = attempts + 1, last_error = left(sqlerrm, 300) where id = ev.id;
    end;
    nid := null;
  end loop;
  return done;
end $$;
