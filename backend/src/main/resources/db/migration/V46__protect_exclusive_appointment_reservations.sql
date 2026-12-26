-- Preserve exclusive reservations when a capacity schedule shares a resource.
CREATE OR REPLACE FUNCTION medhub_prevent_appointment_overlap() RETURNS trigger
LANGUAGE plpgsql AS $$
DECLARE new_resource TEXT; policy TEXT := 'EXCLUSIVE'; capacity INTEGER := 1; overlap_count INTEGER;
BEGIN
  IF NEW.status NOT IN ('BOOKED','CONFIRMED','CHECKED_IN','IN_SERVICE') THEN
    RETURN NEW;
  END IF;
  SELECT resource_key,booking_policy,max_concurrent
    INTO new_resource,policy,capacity
    FROM provider_schedules
   WHERE tenant_id=NEW.tenant_id AND facility_id=NEW.facility_id AND id=NEW.schedule_id;
  PERFORM pg_advisory_xact_lock(hashtextextended(NEW.tenant_id::text||':'||NEW.facility_id::text,0));
  -- A capacity booking must not override an existing exclusive reservation.
  IF policy='CAPACITY' AND EXISTS(
    SELECT 1 FROM appointments a
      LEFT JOIN provider_schedules es ON es.tenant_id=a.tenant_id
       AND es.facility_id=a.facility_id AND es.id=a.schedule_id
     WHERE a.tenant_id=NEW.tenant_id AND a.facility_id=NEW.facility_id
       AND a.id IS DISTINCT FROM NEW.id
       AND a.status IN ('BOOKED','CONFIRMED','CHECKED_IN','IN_SERVICE')
       AND a.starts_at<NEW.ends_at AND a.ends_at>NEW.starts_at
       AND coalesce(es.booking_policy,'EXCLUSIVE')='EXCLUSIVE'
       AND ((NEW.provider_user_id IS NOT NULL AND a.provider_user_id=NEW.provider_user_id)
         OR (new_resource IS NOT NULL AND es.resource_key=new_resource)
         OR (NEW.service_point_id IS NOT NULL AND a.service_point_id=NEW.service_point_id)
         OR (NEW.schedule_id IS NOT NULL AND a.schedule_id=NEW.schedule_id))
  ) THEN
    RAISE EXCEPTION 'Appointment conflicts with an exclusive reservation' USING ERRCODE='23P01';
  END IF;
  IF policy='CAPACITY' THEN
    SELECT count(*) INTO overlap_count
      FROM appointments a
      LEFT JOIN provider_schedules existing_schedule
        ON existing_schedule.tenant_id=a.tenant_id
       AND existing_schedule.facility_id=a.facility_id
       AND existing_schedule.id=a.schedule_id
     WHERE a.tenant_id=NEW.tenant_id AND a.facility_id=NEW.facility_id
       AND a.id IS DISTINCT FROM NEW.id
       AND a.status IN ('BOOKED','CONFIRMED','CHECKED_IN','IN_SERVICE')
       AND a.starts_at < NEW.ends_at AND a.ends_at > NEW.starts_at
       AND (
         (NEW.provider_user_id IS NOT NULL AND a.provider_user_id=NEW.provider_user_id)
         OR (new_resource IS NOT NULL AND existing_schedule.resource_key=new_resource)
         OR (NEW.service_point_id IS NOT NULL AND a.service_point_id=NEW.service_point_id)
         OR (NEW.schedule_id IS NOT NULL AND a.schedule_id=NEW.schedule_id)
       );
    IF overlap_count>=capacity THEN
      RAISE EXCEPTION 'Appointment resource capacity is exhausted for this time'
        USING ERRCODE='23P01';
    END IF;
  ELSIF EXISTS(
    SELECT 1 FROM appointments a
      LEFT JOIN provider_schedules existing_schedule
        ON existing_schedule.tenant_id=a.tenant_id
       AND existing_schedule.facility_id=a.facility_id
       AND existing_schedule.id=a.schedule_id
     WHERE a.tenant_id=NEW.tenant_id AND a.facility_id=NEW.facility_id
       AND a.id IS DISTINCT FROM NEW.id
       AND a.status IN ('BOOKED','CONFIRMED','CHECKED_IN','IN_SERVICE')
       AND a.starts_at < NEW.ends_at AND a.ends_at > NEW.starts_at
       AND (
         (NEW.provider_user_id IS NOT NULL AND a.provider_user_id=NEW.provider_user_id)
         OR (new_resource IS NOT NULL AND existing_schedule.resource_key=new_resource)
         OR (NEW.service_point_id IS NOT NULL AND a.service_point_id=NEW.service_point_id)
         OR (NEW.schedule_id IS NOT NULL AND a.schedule_id=NEW.schedule_id)
       )
  ) THEN
    RAISE EXCEPTION 'Appointment provider or resource is already booked for this time'
      USING ERRCODE='23P01';
  END IF;
  RETURN NEW;
END $$;
