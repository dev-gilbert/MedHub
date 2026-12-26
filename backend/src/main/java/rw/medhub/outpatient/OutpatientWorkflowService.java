package rw.medhub.outpatient;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.*;
import java.util.*;
import rw.medhub.platform.audit.AuditEventService;
import rw.medhub.platform.security.MedHubAuthorization;
import rw.medhub.platform.tenant.TenantContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

/**
 * Transactional use cases for the outpatient MVP. Every public operation
 * authorizes its facility scope before accessing tenant data. Clinical and
 * financial lifecycles are deliberately independent.
 */
@Service
public class OutpatientWorkflowService {
    // Serialize retries before checking the ledger. Hash collisions only cause extra waiting.
    // The transaction-scoped lock is released on commit or rollback.
    private void lockIdempotency(UUID tenant,String operation,String key) {
        jdbc.queryForObject("select 1 from pg_advisory_xact_lock(hashtextextended(?,0))",
            Integer.class,tenant+":"+operation+":"+key);
    }

    private final JdbcTemplate jdbc;
    private final MedHubAuthorization authorization;
    private final AuditEventService audit;

    public OutpatientWorkflowService(JdbcTemplate jdbc, MedHubAuthorization authorization, AuditEventService audit) {
        this.jdbc = jdbc;
        this.authorization = authorization;
        this.audit = audit;
    }

    @Transactional(readOnly = true)
    public List<Map<String,Object>> catalog(UUID facilityId) {
        require(facilityId,"catalog.read");
        return jdbc.queryForList("""
            select s.id,s.department_id,s.service_code,s.display_name,s.description,s.category,s.default_price,
                   s.currency,s.billing_policy,s.requires_order,s.is_active,s.effective_from,s.effective_until,
                   current_version.version_number
              from service_catalog s
              join lateral (select version_number from service_catalog_versions v
                where v.tenant_id=s.tenant_id and v.facility_id=s.facility_id and v.service_id=s.id
                  and v.effective_until is null order by version_number desc limit 1) current_version on true
             where s.tenant_id=? and s.facility_id=? order by s.display_name
            """,tenant(),facilityId);
    }

    @Transactional
    public UUID saveCatalogItem(UUID facilityId, CatalogInput in) {
        require(facilityId,"catalog.manage");
        if(!StringUtils.hasText(in.serviceCode()) || !StringUtils.hasText(in.displayName()))
            throw new IllegalArgumentException("Service code and display name are required");
        if(in.defaultPrice()==null || in.defaultPrice().signum()<0) throw new IllegalArgumentException("Service price cannot be negative");
        String policy=StringUtils.hasText(in.billingPolicy())
            ?oneOf(in.billingPolicy(),"PREPAID","POSTPAID")
            :jdbc.queryForList("select default_policy from facility_billing_policies where tenant_id=? and facility_id=?",
                tenant(),facilityId).stream().findFirst().map(x->String.valueOf(x.get("default_policy"))).orElse("PREPAID");
        String category=oneOf(in.category(),"CONSULTATION","PROCEDURE","LABORATORY","IMAGING","OTHER");
        UUID tenant=tenant(), actor=actor();
        if(in.departmentId()!=null) activeDepartment(facilityId,in.departmentId());
        UUID id=jdbc.queryForObject("""
            insert into service_catalog(tenant_id,facility_id,department_id,service_code,display_name,
              description,category,default_price,currency,billing_policy,requires_order,is_active,effective_from)
            values(?,?,?,?,?,?,?,?,?,?,?,true,current_date) returning id
            """,UUID.class,tenant,facilityId,in.departmentId(),in.serviceCode().trim().toUpperCase(Locale.ROOT),
            in.displayName().trim(),clean(in.description()),category,in.defaultPrice().setScale(2,RoundingMode.HALF_UP),
            currency(in.currency()),policy,in.requiresOrder());
        jdbc.update("""
          insert into service_catalog_versions(tenant_id,facility_id,service_id,version_number,service_code,
            display_name,description,category,default_price,currency,billing_policy,requires_order,
            effective_from,change_reason,created_by)
          values(?,?,?,?,?,?,?,?,?,?,?,?,now(),?,?)
          """,tenant,facilityId,id,1,in.serviceCode().trim().toUpperCase(Locale.ROOT),in.displayName().trim(),
          clean(in.description()),category,in.defaultPrice().setScale(2,RoundingMode.HALF_UP),
          currency(in.currency()),policy,in.requiresOrder(),
          StringUtils.hasText(in.changeReason())?in.changeReason().trim():"INITIAL_CATALOG_CREATION",actor);
        audit.record("catalog.item.created","service_catalog",id.toString(),AuditEventService.Outcome.SUCCESS,
            null,null,facilityId,Map.of("service_code",in.serviceCode().trim().toUpperCase(Locale.ROOT),"version",1));
        return id;
    }

    @Transactional
    public void updateCatalogItem(UUID facilityId, UUID serviceId, CatalogInput in) {
        require(facilityId,"catalog.manage");
        if(in.defaultPrice()==null || in.defaultPrice().signum()<0) throw new IllegalArgumentException("Service price cannot be negative");
        if(!StringUtils.hasText(in.changeReason())||in.changeReason().trim().length()<5)
            throw new IllegalArgumentException("A specific service/tariff change reason is required");
        if(in.departmentId()!=null) activeDepartment(facilityId,in.departmentId());
        UUID tenant=tenant(),actor=actor();
        Map<String,Object> previous=jdbc.queryForMap("""
          select service_code,display_name,description,category,default_price,currency,billing_policy,requires_order
            from service_catalog
           where tenant_id=? and facility_id=? and id=? and is_active=true
           for update
          """,tenant,facilityId,serviceId);
        Map<String,Object> currentVersion=jdbc.queryForMap("""
          select id,version_number from service_catalog_versions
           where tenant_id=? and facility_id=? and service_id=? and effective_until is null
           order by version_number desc limit 1 for update
          """,tenant,facilityId,serviceId);
        int nextVersion=((Number)currentVersion.get("version_number")).intValue()+1;
        jdbc.update("""
          update service_catalog_versions set effective_until=now()
           where tenant_id=? and facility_id=? and id=? and effective_until is null
          """,tenant,facilityId,currentVersion.get("id"));
        String serviceCode=in.serviceCode().trim().toUpperCase(Locale.ROOT);
        String category=oneOf(in.category(),"CONSULTATION","PROCEDURE","LABORATORY","IMAGING","OTHER");
        String currency=currency(in.currency());
        String policy=StringUtils.hasText(in.billingPolicy())
            ?oneOf(in.billingPolicy(),"PREPAID","POSTPAID"):String.valueOf(previous.get("billing_policy"));
        BigDecimal price=in.defaultPrice().setScale(2,RoundingMode.HALF_UP);
        jdbc.update("""
          insert into service_catalog_versions(tenant_id,facility_id,service_id,version_number,service_code,
            display_name,description,category,default_price,currency,billing_policy,requires_order,
            effective_from,change_reason,created_by)
          values(?,?,?,?,?,?,?,?,?,?,?,?,now(),?,?)
          """,tenant,facilityId,serviceId,nextVersion,serviceCode,in.displayName().trim(),clean(in.description()),
          category,price,currency,policy,in.requiresOrder(),in.changeReason().trim(),actor);
        int changed=jdbc.update("""
            update service_catalog set department_id=?,service_code=?,display_name=?,description=?,category=?,
              default_price=?,currency=?,billing_policy=?,requires_order=?,effective_from=current_date,
              effective_until=null,updated_at=now()
             where tenant_id=? and facility_id=? and id=? and is_active=true
            """,in.departmentId(),serviceCode,in.displayName().trim(),clean(in.description()),category,
            price,currency,policy,in.requiresOrder(),tenant,facilityId,serviceId);
        if(changed!=1) throw new IllegalArgumentException("Active service catalog item was not found");
        audit.record("catalog.item.updated","service_catalog",serviceId.toString(),AuditEventService.Outcome.SUCCESS,
            "CHANGE_REASON_RECORDED",null,facilityId,Map.of("change_reason",in.changeReason().trim(),
              "previous_service_code",previous.get("service_code"),"new_service_code",in.serviceCode().trim().toUpperCase(Locale.ROOT),
              "previous_price",previous.get("default_price"),"new_price",in.defaultPrice(),
              "previous_billing_policy",previous.get("billing_policy"),"new_billing_policy",policy,
              "new_version",nextVersion));
    }

    @Transactional
    public void setBillingPolicy(UUID facilityId, BillingPolicyInput in) {
        require(facilityId,"billing.policy.manage");
        String policy=oneOf(in.defaultPolicy(),"PREPAID","POSTPAID");
        UUID actor=actor(),tenant=tenant();
        jdbc.update("""
            insert into facility_billing_policies(tenant_id,facility_id,default_policy,
              allow_postpaid_override,require_payment_before_service,currency,updated_by)
            values(?,?,?,?,?,?,?)
            on conflict(tenant_id,facility_id) do update set
              default_policy=excluded.default_policy,
              allow_postpaid_override=excluded.allow_postpaid_override,
              require_payment_before_service=excluded.require_payment_before_service,
              currency=excluded.currency,updated_by=excluded.updated_by,updated_at=now()
            """,tenant,facilityId,policy,in.allowPostpaidOverride(),in.requirePaymentBeforeService(),
            currency(in.currency()),actor);
        audit.record("billing.policy.updated","facility_billing_policy",facilityId.toString(),
            AuditEventService.Outcome.SUCCESS,null,null,facilityId,
            Map.of("default_policy",policy,"allow_postpaid_override",in.allowPostpaidOverride(),
                   "require_payment_before_service",in.requirePaymentBeforeService()));
    }

    @Transactional
    public void setCatalogStatus(UUID facilityId,UUID serviceId,String status,String reason) {
        require(facilityId,"catalog.manage");
        String target=oneOf(status,"ACTIVE","INACTIVE");
        if(!StringUtils.hasText(reason)||reason.trim().length()<5) throw new IllegalArgumentException("Catalog status change reason is required");
        int changed=jdbc.update("""
          update service_catalog set is_active=?,updated_at=now()
           where tenant_id=? and facility_id=? and id=?
          """,target.equals("ACTIVE"),tenant(),facilityId,serviceId);
        if(changed!=1) throw new IllegalArgumentException("Service catalog item was not found");
        audit.record("catalog.item."+target.toLowerCase(Locale.ROOT),"service_catalog",serviceId.toString(),
          AuditEventService.Outcome.SUCCESS,"STATUS_CHANGE_REASON_RECORDED",null,facilityId,Map.of("reason",reason.trim()));
    }

    @Transactional(readOnly = true)
    public Map<String,Object> billingPolicy(UUID facilityId) {
        require(facilityId,"billing.read");
        List<Map<String,Object>> rows=jdbc.queryForList("""
            select default_policy,allow_postpaid_override,require_payment_before_service,currency
              from facility_billing_policies where tenant_id=? and facility_id=?
            """,tenant(),facilityId);
        if(rows.isEmpty()) return Map.of("default_policy","PREPAID","allow_postpaid_override",false,
            "require_payment_before_service",true,"currency","RWF");
        return rows.get(0);
    }

    @Transactional
    public UUID createSchedule(UUID facilityId, ScheduleInput in) {
        require(facilityId,"schedule.manage");
        String bookingPolicy=oneOf(in.bookingPolicy()==null?"EXCLUSIVE":in.bookingPolicy(),"EXCLUSIVE","CAPACITY");
        if(in.maxConcurrent()<1||in.maxConcurrent()>20||(bookingPolicy.equals("EXCLUSIVE")&&in.maxConcurrent()!=1))
            throw new IllegalArgumentException("Exclusive schedules allow one booking; capacity schedules allow 1–20 concurrent bookings");
        try { ZoneId.of(StringUtils.hasText(in.timezone())?in.timezone():"Africa/Kigali"); }
        catch(java.time.DateTimeException ex) { throw new IllegalArgumentException("Schedule timezone is invalid"); }
        if(in.weekday()<0||in.weekday()>6||in.slotMinutes()<5||in.slotMinutes()>480||
           in.startsAt()==null||in.endsAt()==null||!in.endsAt().isAfter(in.startsAt())||
           in.effectiveFrom()==null||(in.effectiveUntil()!=null&&in.effectiveUntil().isBefore(in.effectiveFrom())))
            throw new IllegalArgumentException("Invalid provider/resource schedule");
        activeDepartment(facilityId,in.departmentId());
        if(in.servicePointId()!=null) activeServicePoint(facilityId,in.departmentId(),in.servicePointId());
        if(in.providerUserId()!=null) {
            Boolean provider=jdbc.queryForObject("""
              select exists(select 1 from facility_memberships fm join tenant_memberships tm
                on tm.tenant_id=fm.tenant_id and tm.id=fm.membership_id
               where fm.tenant_id=? and fm.facility_id=? and tm.user_id=? and tm.membership_status='ACTIVE')
              """,Boolean.class,tenant(),facilityId,in.providerUserId());
            if(!Boolean.TRUE.equals(provider)) throw new IllegalArgumentException("Provider must be an active member of this facility");
        }
        UUID id=jdbc.queryForObject("""
            insert into provider_schedules(tenant_id,facility_id,department_id,service_point_id,
              provider_user_id,resource_key,weekday,starts_at,ends_at,slot_minutes,effective_from,
              effective_until,timezone,booking_policy,max_concurrent)
            values(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?) returning id
            """,UUID.class,tenant(),facilityId,in.departmentId(),in.servicePointId(),in.providerUserId(),
            clean(in.resourceKey()),in.weekday(),in.startsAt(),in.endsAt(),in.slotMinutes(),in.effectiveFrom(),
            in.effectiveUntil(),StringUtils.hasText(in.timezone())?in.timezone():"Africa/Kigali",bookingPolicy,in.maxConcurrent());
        audit.record("schedule.created","provider_schedule",id.toString(),AuditEventService.Outcome.SUCCESS,
            null,null,facilityId,Map.of("weekday",in.weekday(),"slot_minutes",in.slotMinutes(),
              "booking_policy",bookingPolicy,"max_concurrent",in.maxConcurrent()));
        return id;
    }

    @Transactional(readOnly = true)
    public List<Map<String,Object>> schedules(UUID facilityId) {
        require(facilityId,"appointment.read");
        return jdbc.queryForList("""
            select id,department_id,service_point_id,provider_user_id,resource_key,weekday,
              starts_at,ends_at,slot_minutes,effective_from,effective_until,timezone,is_active,booking_policy,max_concurrent
              from provider_schedules where tenant_id=? and facility_id=? and is_active order by weekday,starts_at
            """,tenant(),facilityId);
    }

    @Transactional
    public List<Map<String,Object>> appointments(UUID facilityId, OffsetDateTime from, OffsetDateTime to) {
        require(facilityId,"appointment.read");
        range(from,to);
        List<Map<String,Object>> rows=jdbc.queryForList("""
            select a.id,a.appointment_number,a.patient_id,a.department_id,a.service_point_id,
              a.provider_user_id,a.schedule_id,a.appointment_type,a.status,a.starts_at,a.ends_at,
              a.reason,a.cancellation_reason,p.medical_record_number,p.given_name,p.family_name
             from appointments a join patient_records p
               on p.tenant_id=a.tenant_id and p.id=a.patient_id
             join patient_facility_access pfa on pfa.tenant_id=a.tenant_id
               and pfa.facility_id=a.facility_id and pfa.patient_id=a.patient_id and pfa.access_status='ACTIVE'
            where a.tenant_id=? and a.facility_id=? and a.starts_at < ? and a.ends_at > ?
            order by a.starts_at limit 500
            """,tenant(),facilityId,to,from);
        auditRead("outpatient.appointments.read","appointment_worklist",facilityId,rows.size());
        return rows;
    }

    @Transactional
    public UUID bookAppointment(UUID facilityId, AppointmentInput in) {
        require(facilityId,"appointment.manage");
        AppointmentInput resolved=resolveScheduleDefaults(facilityId,in);
        validateAppointment(facilityId,resolved);
        UUID tenant=tenant(),actor=actor();
        String number=nextNumber(facilityId,"APPT");
        UUID id=jdbc.queryForObject("""
            insert into appointments(tenant_id,facility_id,patient_id,department_id,service_point_id,
              provider_user_id,schedule_id,appointment_number,appointment_type,status,starts_at,ends_at,reason,created_by)
            values(?,?,?,?,?,?,?,?,'BOOKED','BOOKED',?,?,?,?) returning id
            """,UUID.class,tenant,facilityId,resolved.patientId(),resolved.departmentId(),resolved.servicePointId(),
            resolved.providerUserId(),resolved.scheduleId(),number,resolved.startsAt(),resolved.endsAt(),clean(resolved.reason()),actor);
        audit.record("appointment.booked","appointment",id.toString(),AuditEventService.Outcome.SUCCESS,
            null,null,facilityId,Map.of("appointment_number",number));
        return id;
    }

    @Transactional
    public void rescheduleAppointment(UUID facilityId,UUID appointmentId,RescheduleInput in) {
        require(facilityId,"appointment.manage");
        if(!StringUtils.hasText(in.reason())||in.reason().trim().length()<5)
            throw new IllegalArgumentException("A specific rescheduling reason is required");
        Map<String,Object> current=lockRow("appointments",facilityId,appointmentId);
        requirePatientAccess(facilityId,(UUID)current.get("patient_id"));
        if(!Set.of("BOOKED","CONFIRMED").contains(String.valueOf(current.get("status"))))
            throw new IllegalStateException("Only booked or confirmed appointments can be rescheduled");
        AppointmentInput proposed=resolveScheduleDefaults(facilityId,new AppointmentInput(
            (UUID)current.get("patient_id"),in.departmentId(),in.servicePointId(),in.providerUserId(),
            in.scheduleId(),in.startsAt(),in.endsAt(),String.valueOf(current.get("reason")==null?"":current.get("reason"))));
        validateAppointment(facilityId,proposed);
        jdbc.update("""
          update appointments set department_id=?,service_point_id=?,provider_user_id=?,schedule_id=?,
            starts_at=?,ends_at=?,last_reschedule_reason=?,rescheduled_at=now(),rescheduled_by=?,updated_at=now()
           where tenant_id=? and facility_id=? and id=?
          """,proposed.departmentId(),proposed.servicePointId(),proposed.providerUserId(),proposed.scheduleId(),
          proposed.startsAt(),proposed.endsAt(),in.reason().trim(),actor(),tenant(),facilityId,appointmentId);
        audit.record("appointment.rescheduled","appointment",appointmentId.toString(),AuditEventService.Outcome.SUCCESS,
          "RESCHEDULE_REASON_RECORDED",null,facilityId,Map.of("reason_length",in.reason().trim().length()));
    }

    @Transactional(readOnly = true)
    public List<Map<String,Object>> availability(UUID facilityId,UUID scheduleId,LocalDate date) {
        require(facilityId,"appointment.read");
        Map<String,Object> schedule=jdbc.queryForMap("""
          select resource_key,provider_user_id,service_point_id,weekday,starts_at,ends_at,slot_minutes,
            effective_from,effective_until,timezone,booking_policy,max_concurrent,is_active
           from provider_schedules where tenant_id=? and facility_id=? and id=?
          """,tenant(),facilityId,scheduleId);
        if(!Boolean.TRUE.equals(schedule.get("is_active"))) throw new IllegalStateException("Schedule is inactive");
        ZoneId zone=ZoneId.of(String.valueOf(schedule.get("timezone")));
        if(date==null||date.getDayOfWeek().getValue()%7!=((Number)schedule.get("weekday")).intValue())
            throw new IllegalArgumentException("Date does not match the schedule weekday");
        if(date.isBefore(LocalDate.parse(String.valueOf(schedule.get("effective_from"))))||
          (schedule.get("effective_until")!=null&&date.isAfter(LocalDate.parse(String.valueOf(schedule.get("effective_until"))))))
            throw new IllegalArgumentException("Date is outside the schedule effective period");
        LocalTime start=LocalTime.parse(String.valueOf(schedule.get("starts_at")));
        LocalTime end=LocalTime.parse(String.valueOf(schedule.get("ends_at")));
        int minutes=((Number)schedule.get("slot_minutes")).intValue();
        int capacity=((Number)schedule.get("max_concurrent")).intValue();
        boolean exclusive="EXCLUSIVE".equals(schedule.get("booking_policy"));
        List<Map<String,Object>> slots=new ArrayList<>();
        for(LocalDateTime local=date.atTime(start);local.plusMinutes(minutes).toLocalTime().compareTo(end)<=0;
            local=local.plusMinutes(minutes)) {
            OffsetDateTime from=local.atZone(zone).toOffsetDateTime();
            OffsetDateTime to=local.plusMinutes(minutes).atZone(zone).toOffsetDateTime();
            Integer booked=jdbc.queryForObject("""
              select count(*) from appointments a
                left join provider_schedules ps on ps.tenant_id=a.tenant_id
                  and ps.facility_id=a.facility_id and ps.id=a.schedule_id
               where a.tenant_id=? and a.facility_id=? and a.status in ('BOOKED','CONFIRMED','CHECKED_IN','IN_SERVICE')
                 and a.starts_at<? and a.ends_at>?
                 and ((?::uuid is not null and a.provider_user_id=?)
                   or (?::text is not null and ps.resource_key=?)
                   or (?::uuid is not null and a.service_point_id=?)
                   or a.schedule_id=?)
              """,Integer.class,tenant(),facilityId,to,from,schedule.get("provider_user_id"),schedule.get("provider_user_id"),
              schedule.get("resource_key"),schedule.get("resource_key"),schedule.get("service_point_id"),
              schedule.get("service_point_id"),scheduleId);
            boolean available=exclusive?booked==0:booked<capacity;
            slots.add(Map.of("startsAt",from,"endsAt",to,"available",available,
                "remainingCapacity",Math.max(0,capacity-booked)));
            if(slots.size()>100) throw new IllegalArgumentException("Schedule produces too many slots for one day");
        }
        return slots;
    }

    @Transactional
    public CheckInResult createWalkIn(UUID facilityId, WalkInInput in) {
        require(facilityId,"appointment.manage");
        requirePatientAccess(facilityId,in.patientId());
        activeDepartment(facilityId,in.departmentId());
        activeServicePoint(facilityId,in.departmentId(),in.servicePointId());
        OffsetDateTime now=OffsetDateTime.now();
        UUID tenant=tenant(),actor=actor();
        String number=nextNumber(facilityId,"APPT");
        UUID appointment=jdbc.queryForObject("""
            insert into appointments(tenant_id,facility_id,patient_id,department_id,service_point_id,
              appointment_number,appointment_type,status,starts_at,ends_at,reason,created_by,checked_in_at)
            values(?,?,?,?,?,?,'WALK_IN','CHECKED_IN',?,?,?, ?,now()) returning id
            """,UUID.class,tenant,facilityId,in.patientId(),in.departmentId(),in.servicePointId(),
            number,now,now.plusMinutes(15),clean(in.reason()),actor);
        UUID ticket=createQueueTicket(facilityId,appointment,in.patientId(),in.servicePointId(),actor,"ROUTINE");
        audit.record("walk_in.registered","appointment",appointment.toString(),AuditEventService.Outcome.SUCCESS,
            null,null,facilityId,Map.of("appointment_number",number));
        return new CheckInResult(appointment,ticket,number);
    }

    @Transactional
    public CheckInResult transitionAppointment(UUID facilityId, UUID appointmentId, AppointmentTransition in) {
        require(facilityId,"appointment.manage");
        String target=oneOf(in.status(),"CONFIRMED","CHECKED_IN","CANCELLED","NO_SHOW");
        UUID tenant=tenant();
        Map<String,Object> row=lockRow("appointments",facilityId,appointmentId);
        requirePatientAccess(facilityId,(UUID)row.get("patient_id"));
        String current=String.valueOf(row.get("status"));
        if(!appointmentTransitionAllowed(current,target)) throw new IllegalStateException("Invalid appointment transition "+current+" -> "+target);
        if(target.equals("CANCELLED")&&Boolean.TRUE.equals(jdbc.queryForObject("""
          select exists(select 1 from encounters where tenant_id=? and facility_id=? and appointment_id=?
            and status in ('OPEN','IN_PROGRESS'))
          """,Boolean.class,tenant,facilityId,appointmentId)))
            throw new IllegalStateException("Cancel the active encounter with a reason before cancelling its appointment");
        if(Set.of("CANCELLED","NO_SHOW").contains(target)&&(!StringUtils.hasText(in.reason())||in.reason().trim().length()<5))
            throw new IllegalArgumentException("A specific reason of at least five characters is required for cancellation or no-show");
        if(target.equals("CHECKED_IN")&&row.get("service_point_id")==null) throw new IllegalStateException("Assign a service point before check-in");
        int changed=jdbc.update("""
            update appointments set status=?,cancellation_reason=?,checked_in_at=
              case when ?='CHECKED_IN' then now() else checked_in_at end,updated_at=now()
             where tenant_id=? and facility_id=? and id=? and status=?
            """,target,Set.of("CANCELLED","NO_SHOW").contains(target)?in.reason().trim():row.get("cancellation_reason"),
            target,tenant,facilityId,appointmentId,current);
        if(changed!=1) throw new IllegalStateException("Appointment changed concurrently; refresh and retry");
        UUID ticket=null;
        if(target.equals("CHECKED_IN")) {
            ticket=createQueueTicket(facilityId,appointmentId,
                (UUID)row.get("patient_id"),(UUID)row.get("service_point_id"),actor(),"ROUTINE");
        } else if(target.equals("CANCELLED")) {
            List<Map<String,Object>> activeTickets=jdbc.queryForList("""
              select id,status from queue_tickets
               where tenant_id=? and facility_id=? and appointment_id=?
                 and status in ('WAITING','CALLED','IN_SERVICE')
               for update
              """,tenant,facilityId,appointmentId);
            for(Map<String,Object> activeTicket:activeTickets) {
                jdbc.update("""
                  update queue_tickets set status='CANCELLED',completed_at=now(),cancellation_reason=?
                   where tenant_id=? and facility_id=? and id=? and status=?
                  """,in.reason().trim(),tenant,facilityId,activeTicket.get("id"),activeTicket.get("status"));
            }
        }
        audit.record("appointment."+target.toLowerCase(Locale.ROOT),"appointment",appointmentId.toString(),
            AuditEventService.Outcome.SUCCESS,Set.of("CANCELLED","NO_SHOW").contains(target)?"REASON_RECORDED":null,null,
            facilityId,Set.of("CANCELLED","NO_SHOW").contains(target)
                ?Map.of("from",current,"to",target,"reason",in.reason().trim())
                :Map.of("from",current,"to",target));
        return new CheckInResult(appointmentId,ticket,String.valueOf(row.get("appointment_number")));
    }

    @Transactional
    public List<Map<String,Object>> queue(UUID facilityId, UUID servicePointId) {
        require(facilityId,"appointment.read");
        List<Map<String,Object>> rows=jdbc.queryForList("""
            select q.id,q.ticket_number,q.status,q.priority_code,q.arrived_at,q.called_at,
              q.service_started_at,q.completed_at,q.appointment_id,q.patient_id,
              p.medical_record_number,p.given_name,p.family_name
             from queue_tickets q join patient_records p
               on p.tenant_id=q.tenant_id and p.id=q.patient_id
             join patient_facility_access pfa on pfa.tenant_id=q.tenant_id
               and pfa.facility_id=q.facility_id and pfa.patient_id=q.patient_id and pfa.access_status='ACTIVE'
            where q.tenant_id=? and q.facility_id=? and q.service_point_id=?
              and q.status in ('WAITING','CALLED','IN_SERVICE')
            order by case q.priority_code when 'URGENT' then 0 when 'HIGH' then 1 else 2 end,q.arrived_at
            """,tenant(),facilityId,servicePointId);
        auditRead("outpatient.queue.read","queue_worklist",facilityId,rows.size());
        return rows;
    }

    @Transactional
    public void transitionQueue(UUID facilityId, UUID ticketId, QueueTransition in) {
        require(facilityId,"queue.manage");
        String target=oneOf(in.status(),"CALLED","WAITING","IN_SERVICE","COMPLETED","CANCELLED","LEFT");
        if(Set.of("CANCELLED","LEFT").contains(target)&&(!StringUtils.hasText(in.reason())||in.reason().trim().length()<5))
            throw new IllegalArgumentException("A specific reason of at least five characters is required for queue cancellation or patient-left status");
        UUID tenant=tenant();
        Map<String,Object> row=lockRow("queue_tickets",facilityId,ticketId);
        requirePatientAccess(facilityId,(UUID)row.get("patient_id"));
        String current=String.valueOf(row.get("status"));
        if(!queueTransitionAllowed(current,target)) throw new IllegalStateException("Invalid queue transition "+current+" -> "+target);
        if(Set.of("CANCELLED","LEFT").contains(target)&&Boolean.TRUE.equals(jdbc.queryForObject("""
          select exists(select 1 from encounters where tenant_id=? and facility_id=? and queue_ticket_id=?
            and status in ('OPEN','IN_PROGRESS'))
          """,Boolean.class,tenant,facilityId,ticketId)))
            throw new IllegalStateException("Cancel the active encounter with a reason before cancelling or leaving its queue ticket");
        int changed=jdbc.update("""
            update queue_tickets set status=?,called_at=case when ?='CALLED' then now() else called_at end,
              service_started_at=case when ?='IN_SERVICE' then now() else service_started_at end,
              completed_at=case when ? in ('COMPLETED','CANCELLED','LEFT') then now() else completed_at end,
              cancellation_reason=case when ? in ('CANCELLED','LEFT') then ? else cancellation_reason end
             where tenant_id=? and facility_id=? and id=? and status=?
            """,target,target,target,target,target,in.reason(),tenant,facilityId,ticketId,current);
        if(changed!=1) throw new IllegalStateException("Queue ticket changed concurrently");
        UUID appointment=(UUID)row.get("appointment_id");
        if(appointment!=null&&target.equals("IN_SERVICE")) updateAppointmentFromQueue(facilityId,appointment,"IN_SERVICE");
        if(appointment!=null&&target.equals("COMPLETED")) updateAppointmentFromQueue(facilityId,appointment,"COMPLETED");
        if(appointment!=null&&Set.of("CANCELLED","LEFT").contains(target)) {
            Map<String,Object> linked=lockRow("appointments",facilityId,appointment);
            String appointmentStatus=String.valueOf(linked.get("status"));
            if(Set.of("CHECKED_IN","IN_SERVICE").contains(appointmentStatus)) {
                jdbc.update("""
                  update appointments set status='CANCELLED',cancellation_reason=?,updated_at=now()
                   where tenant_id=? and facility_id=? and id=?
                  """,in.reason().trim(),tenant,facilityId,appointment);
            }
        }
        audit.record("queue."+target.toLowerCase(Locale.ROOT),"queue_ticket",ticketId.toString(),
            AuditEventService.Outcome.SUCCESS,Set.of("CANCELLED","LEFT").contains(target)?"REASON_RECORDED":null,null,facilityId,
            Set.of("CANCELLED","LEFT").contains(target)
                ?Map.of("from",current,"to",target,"reason",in.reason().trim())
                :Map.of("from",current,"to",target));
    }

    @Transactional
    public List<Map<String,Object>> triageProtocols(UUID facilityId) {
        require(facilityId,"triage.protocol.read");
        List<Map<String,Object>> rows=jdbc.queryForList("""
          select id,protocol_code,protocol_version,display_name,acuity_codes::text as acuity_codes,
            status,effective_from,effective_until,change_reason,created_by,approved_by,approved_at
           from facility_triage_protocols
          where tenant_id=? and facility_id=?
          order by created_at desc
          """,tenant(),facilityId);
        auditRead("outpatient.triage_protocols.read","facility_triage_protocol",facilityId,rows.size());
        return rows;
    }

    @Transactional
    public UUID createTriageProtocol(UUID facilityId,TriageProtocolInput in) {
        require(facilityId,"triage.protocol.manage");
        if(!StringUtils.hasText(in.protocolCode())||!StringUtils.hasText(in.protocolVersion())||
           !StringUtils.hasText(in.displayName())||!StringUtils.hasText(in.changeReason())||
           in.changeReason().trim().length()<5||in.effectiveFrom()==null||
           (in.effectiveUntil()!=null&&in.effectiveUntil().isBefore(in.effectiveFrom())))
            throw new IllegalArgumentException("Protocol identity, effective date and a specific governance reason are required");
        if(in.acuityCodes()==null||in.acuityCodes().isEmpty()||in.acuityCodes().size()>20)
            throw new IllegalArgumentException("A protocol must define between 1 and 20 acuity codes");
        List<String> codes=in.acuityCodes().stream().map(x->{
            if(!StringUtils.hasText(x)||!x.trim().matches("^[A-Za-z0-9_-]{1,40}$"))
                throw new IllegalArgumentException("Acuity codes must be 1–40 letters, numbers, underscores or hyphens");
            return x.trim().toUpperCase(Locale.ROOT);
        }).distinct().toList();
        if(codes.size()!=in.acuityCodes().size())
            throw new IllegalArgumentException("Acuity codes must be unique");
        String acuityJson="["+codes.stream().map(x->"\""+x+"\"").collect(java.util.stream.Collectors.joining(","))+"]";
        UUID id=jdbc.queryForObject("""
          insert into facility_triage_protocols(tenant_id,facility_id,protocol_code,protocol_version,
            display_name,acuity_codes,status,effective_from,effective_until,change_reason,created_by)
          values(?,?,?,?,?,?::jsonb,'DRAFT',?,?,?,?) returning id
          """,UUID.class,tenant(),facilityId,in.protocolCode().trim().toUpperCase(Locale.ROOT),
          in.protocolVersion().trim(),in.displayName().trim(),acuityJson,in.effectiveFrom(),
          in.effectiveUntil(),in.changeReason().trim(),actor());
        audit.record("triage.protocol.drafted","facility_triage_protocol",id.toString(),
          AuditEventService.Outcome.SUCCESS,"GOVERNANCE_REASON_RECORDED",null,facilityId,
          Map.of("protocol_code",in.protocolCode().trim().toUpperCase(Locale.ROOT),"version",in.protocolVersion().trim()));
        return id;
    }

    @Transactional
    public void approveTriageProtocol(UUID facilityId,UUID protocolId) {
        require(facilityId,"triage.protocol.approve");
        Map<String,Object> protocol=jdbc.queryForMap("""
          select status,created_by,protocol_code,protocol_version
            from facility_triage_protocols
           where tenant_id=? and facility_id=? and id=? for update
          """,tenant(),facilityId,protocolId);
        if(!"DRAFT".equals(protocol.get("status")))
            throw new IllegalStateException("Only a draft triage protocol can be approved");
        UUID approver=actor();
        if(approver.equals(protocol.get("created_by")))
            throw new org.springframework.security.access.AccessDeniedException("The protocol author cannot approve their own protocol");
        jdbc.update("""
          update facility_triage_protocols set status='APPROVED',approved_by=?,approved_at=now()
           where tenant_id=? and facility_id=? and id=? and status='DRAFT'
          """,approver,tenant(),facilityId,protocolId);
        audit.record("triage.protocol.approved","facility_triage_protocol",protocolId.toString(),
          AuditEventService.Outcome.SUCCESS,"INDEPENDENT_CLINICAL_APPROVAL",null,facilityId,
          Map.of("protocol_code",protocol.get("protocol_code"),"version",protocol.get("protocol_version")));
    }

    @Transactional
    public void retireTriageProtocol(UUID facilityId,UUID protocolId,String reason) {
        require(facilityId,"triage.protocol.approve");
        if(!StringUtils.hasText(reason)||reason.trim().length()<5)
            throw new IllegalArgumentException("A specific retirement reason is required");
        Map<String,Object> protocol=jdbc.queryForMap("""
          select status,protocol_code,protocol_version
            from facility_triage_protocols
           where tenant_id=? and facility_id=? and id=? for update
          """,tenant(),facilityId,protocolId);
        if(!"APPROVED".equals(protocol.get("status")))
            throw new IllegalStateException("Only an approved protocol can be retired");
        jdbc.update("""
          update facility_triage_protocols set status='RETIRED',retired_by=?,retired_at=now(),retirement_reason=?
           where tenant_id=? and facility_id=? and id=? and status='APPROVED'
          """,actor(),reason.trim(),tenant(),facilityId,protocolId);
        audit.record("triage.protocol.retired","facility_triage_protocol",protocolId.toString(),
          AuditEventService.Outcome.SUCCESS,"RETIREMENT_REASON_RECORDED",null,facilityId,
          Map.of("reason",reason.trim(),"protocol_code",protocol.get("protocol_code")));
    }

    @Transactional
    public UUID recordTriage(UUID facilityId, TriageInput in) {
        require(facilityId,"triage.record");
        if(in.systolicBp()!=null&&in.diastolicBp()!=null&&in.systolicBp()<=in.diastolicBp())
            throw new IllegalArgumentException("Systolic pressure must exceed diastolic pressure");
        boolean escalated=StringUtils.hasText(in.escalationReason());
        if(escalated) require(facilityId,"triage.escalate");
        if(escalated&&(!StringUtils.hasText(in.escalationReason())||in.escalationReason().trim().length()<5))
            throw new IllegalArgumentException("A specific triage escalation reason is required");
        if(escalated&&in.handoffTo()==null) throw new IllegalArgumentException("A handoff recipient is required when escalating triage");
        if(!escalated&&in.handoffTo()!=null) throw new IllegalArgumentException("A handoff recipient requires an escalation reason");
        if(in.handoffTo()!=null) {
            UUID actorId=actor();
            if(actorId.equals(in.handoffTo())) throw new IllegalArgumentException("Triage handoff must be assigned to another active facility member");
            Boolean member=jdbc.queryForObject("""
              select exists(select 1 from facility_memberships fm join tenant_memberships tm
                on tm.tenant_id=fm.tenant_id and tm.id=fm.membership_id
               where fm.tenant_id=? and fm.facility_id=? and tm.user_id=? and tm.membership_status='ACTIVE')
              """,Boolean.class,tenant(),facilityId,in.handoffTo());
            if(!Boolean.TRUE.equals(member)) throw new IllegalArgumentException("Triage handoff recipient must be an active member of this facility");
        }
        requirePatientAccess(facilityId,in.patientId());
        if(!StringUtils.hasText(in.protocolCode())||!StringUtils.hasText(in.protocolVersion())||!StringUtils.hasText(in.acuityCode()))
            throw new IllegalArgumentException("A clinician-assigned acuity and an approved facility triage protocol are required");
        Boolean approvedProtocol=jdbc.queryForObject("""
          select exists(select 1 from facility_triage_protocols
            where tenant_id=? and facility_id=? and protocol_code=? and protocol_version=?
              and status='APPROVED' and effective_from<=current_date
              and (effective_until is null or effective_until>=current_date)
              and jsonb_exists(acuity_codes, ?))
          """,Boolean.class,tenant(),facilityId,in.protocolCode().trim().toUpperCase(Locale.ROOT),
          in.protocolVersion().trim(),in.acuityCode().trim().toUpperCase(Locale.ROOT));
        if(!Boolean.TRUE.equals(approvedProtocol))
            throw new IllegalArgumentException("The selected triage protocol/version or acuity code is not approved and effective at this facility");
        UUID linkedAppointmentId=in.appointmentId();
        if(in.queueTicketId()!=null) {
            Map<String,Object> queueRow=lockRow("queue_tickets",facilityId,in.queueTicketId());
            if(!Objects.equals(queueRow.get("patient_id"),in.patientId()))
                throw new IllegalArgumentException("Triage patient does not match the queue ticket patient");
            if(!Set.of("WAITING","CALLED","IN_SERVICE").contains(String.valueOf(queueRow.get("status"))))
                throw new IllegalStateException("Triage requires an active queue ticket");
            UUID queueAppointmentId=(UUID)queueRow.get("appointment_id");
            if(linkedAppointmentId!=null&&!Objects.equals(linkedAppointmentId,queueAppointmentId))
                throw new IllegalArgumentException("Triage appointment and queue ticket references do not match");
            if(linkedAppointmentId==null) linkedAppointmentId=queueAppointmentId;
        }
        if(linkedAppointmentId!=null) {
            Map<String,Object> appointmentRow=lockRow("appointments",facilityId,linkedAppointmentId);
            if(!Objects.equals(appointmentRow.get("patient_id"),in.patientId()))
                throw new IllegalArgumentException("Triage patient does not match the appointment patient");
            if(!Set.of("CHECKED_IN","IN_SERVICE").contains(String.valueOf(appointmentRow.get("status"))))
                throw new IllegalStateException("Triage requires a checked-in appointment");
        }
        if(in.handoffTo()!=null) {
            Boolean member=jdbc.queryForObject("""
              select exists(select 1 from facility_memberships fm join tenant_memberships tm
                on tm.tenant_id=fm.tenant_id and tm.id=fm.membership_id
                where fm.tenant_id=? and fm.facility_id=? and tm.user_id=? and tm.membership_status='ACTIVE')
              """,Boolean.class,tenant(),facilityId,in.handoffTo());
            if(!Boolean.TRUE.equals(member)) throw new IllegalArgumentException("Handoff recipient is not an active member of this facility");
        }
        UUID id=jdbc.queryForObject("""
            insert into triage_observations(tenant_id,facility_id,patient_id,appointment_id,queue_ticket_id,
              recorded_by,temperature_c,systolic_bp,diastolic_bp,pulse_bpm,respiratory_rate,
              oxygen_saturation,weight_kg,height_cm,pain_score,acuity_code,protocol_code,
              protocol_version,escalation_reason,handoff_to,notes)
            values(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?) returning id
            """,UUID.class,tenant(),facilityId,in.patientId(),linkedAppointmentId,in.queueTicketId(),actor(),
            in.temperatureC(),in.systolicBp(),in.diastolicBp(),in.pulseBpm(),in.respiratoryRate(),
            in.oxygenSaturation(),in.weightKg(),in.heightCm(),in.painScore(),clean(in.acuityCode()),
            clean(in.protocolCode()),clean(in.protocolVersion()),clean(in.escalationReason()),in.handoffTo(),clean(in.notes()));
        audit.record(escalated?"triage.escalated":"triage.observation.recorded","triage_observation",id.toString(),
            AuditEventService.Outcome.SUCCESS,escalated?"CLINICIAN_REVIEW_REQUIRED":null,null,facilityId,
            Map.of("handoff_requested",in.handoffTo()!=null));
        return id;
    }

    @Transactional
    public List<Map<String,Object>> triageObservations(UUID facilityId, UUID patientId) {
        require(facilityId,"triage.read");
        List<Map<String,Object>> rows=jdbc.queryForList("""
          select t.id,t.patient_id,t.appointment_id,t.queue_ticket_id,t.recorded_by,t.observed_at,
            temperature_c,systolic_bp,diastolic_bp,pulse_bpm,respiratory_rate,oxygen_saturation,
            weight_kg,height_cm,pain_score,acuity_code,protocol_code,protocol_version,
            escalation_reason,handoff_to,handoff_acknowledged_by,handoff_acknowledged_at,notes
           from triage_observations t join patient_facility_access pfa
             on pfa.tenant_id=t.tenant_id and pfa.facility_id=t.facility_id
            and pfa.patient_id=t.patient_id and pfa.access_status='ACTIVE'
          where t.tenant_id=? and t.facility_id=? and (? is null or t.patient_id=?)
          order by t.observed_at desc limit 200
          """,tenant(),facilityId,patientId,patientId);
        auditRead("outpatient.triage.read","triage_observation",facilityId,rows.size());
        return rows;
    }

    @Transactional
    public void acknowledgeTriageHandoff(UUID facilityId,UUID observationId) {
        require(facilityId,"triage.handoff.acknowledge");
        Map<String,Object> row=jdbc.queryForMap("""
          select patient_id,handoff_to,handoff_acknowledged_at from triage_observations
           where tenant_id=? and facility_id=? and id=? for update
          """,tenant(),facilityId,observationId);
        requirePatientAccess(facilityId,(UUID)row.get("patient_id"));
        if(row.get("handoff_to")==null) throw new IllegalStateException("This observation has no assigned handoff");
        if(row.get("handoff_acknowledged_at")!=null) throw new IllegalStateException("Triage handoff has already been acknowledged");
        UUID actor=actor(),recipient=(UUID)row.get("handoff_to");
        if(!actor.equals(recipient))
            throw new org.springframework.security.access.AccessDeniedException("Only the assigned handoff recipient may acknowledge this handoff");
        jdbc.update("""
          update triage_observations set handoff_acknowledged_by=?,handoff_acknowledged_at=now()
           where tenant_id=? and facility_id=? and id=? and handoff_acknowledged_at is null
          """,actor,tenant(),facilityId,observationId);
        audit.record("triage.handoff.acknowledged","triage_observation",observationId.toString(),
          AuditEventService.Outcome.SUCCESS,null,null,facilityId,Map.of("recipient_acknowledged",actor.equals(recipient)));
    }

    @Transactional
    public UUID openEncounter(UUID facilityId, EncounterInput in) {
        require(facilityId,"encounter.create");
        requirePatientAccess(facilityId,in.patientId());
        UUID linkedAppointmentId=in.appointmentId();
        if(in.queueTicketId()!=null) {
            Map<String,Object> q=lockRow("queue_tickets",facilityId,in.queueTicketId());
            if(!Objects.equals(q.get("patient_id"),in.patientId())||!"IN_SERVICE".equals(q.get("status")))
                throw new IllegalStateException("Encounter requires this patient's queue ticket to be in service");
            UUID queueAppointment=(UUID)q.get("appointment_id");
            if(linkedAppointmentId!=null&&!Objects.equals(linkedAppointmentId,queueAppointment))
                throw new IllegalArgumentException("Queue ticket and appointment references do not match");
            if(linkedAppointmentId==null) linkedAppointmentId=queueAppointment;
        }
        if(linkedAppointmentId!=null) {
            Map<String,Object> a=lockRow("appointments",facilityId,linkedAppointmentId);
            if(!Objects.equals(a.get("patient_id"),in.patientId())) throw new IllegalArgumentException("Appointment belongs to another patient");
            if(!Set.of("CHECKED_IN","IN_SERVICE").contains(String.valueOf(a.get("status"))))
                throw new IllegalStateException("Encounter requires an appointment that has checked in");
        }
        if(in.queueTicketId()!=null&&Boolean.TRUE.equals(jdbc.queryForObject("""
          select exists(select 1 from encounters where tenant_id=? and facility_id=? and queue_ticket_id=?
            and status in ('OPEN','IN_PROGRESS'))
          """,Boolean.class,tenant(),facilityId,in.queueTicketId())))
            throw new IllegalStateException("An active encounter already exists for this queue ticket");
        String type=oneOf(in.encounterType(),"OUTPATIENT","EMERGENCY","FOLLOW_UP");
        UUID creator=actor();
        UUID attending=in.attendingUserId()==null?creator:in.attendingUserId();
        Boolean activeClinician=jdbc.queryForObject("""
          select exists(select 1 from facility_memberships fm join tenant_memberships tm
            on tm.tenant_id=fm.tenant_id and tm.id=fm.membership_id
           where fm.tenant_id=? and fm.facility_id=? and tm.user_id=? and tm.membership_status='ACTIVE')
          """,Boolean.class,tenant(),facilityId,attending);
        if(!Boolean.TRUE.equals(activeClinician))
            throw new IllegalArgumentException("Encounter attending clinician must be an active member of this facility");
        UUID id=jdbc.queryForObject("""
          insert into encounters(tenant_id,facility_id,patient_id,appointment_id,queue_ticket_id,
            encounter_number,encounter_type,status,attending_user_id,created_by)
          values(?,?,?,?,?,? ,?,'OPEN',?,?) returning id
          """,UUID.class,tenant(),facilityId,in.patientId(),linkedAppointmentId,in.queueTicketId(),
          nextNumber(facilityId,"ENC"),type,attending,creator);
        audit.record("encounter.opened","encounter",id.toString(),AuditEventService.Outcome.SUCCESS,
            null,null,facilityId,Map.of("encounter_type",type));
        return id;
    }

    @Transactional
    public void transitionEncounter(UUID facilityId, UUID encounterId, EncounterTransition in) {
        String target=oneOf(in.status(),"IN_PROGRESS","COMPLETED","CANCELLED");
        String permission=switch(target) {
            case "IN_PROGRESS" -> "encounter.start";
            case "COMPLETED" -> "encounter.close";
            case "CANCELLED" -> "encounter.cancel";
            default -> throw new IllegalArgumentException("Unsupported encounter transition");
        };
        require(facilityId,permission);
        Map<String,Object> row=lockRow("encounters",facilityId,encounterId);
        requirePatientAccess(facilityId,(UUID)row.get("patient_id"));
        String current=String.valueOf(row.get("status"));
        if(!(current.equals("OPEN")&&Set.of("IN_PROGRESS","CANCELLED").contains(target)
          ||current.equals("IN_PROGRESS")&&Set.of("COMPLETED","CANCELLED").contains(target)))
            throw new IllegalStateException("Invalid encounter transition "+current+" -> "+target);
        if(target.equals("COMPLETED")) {
            Boolean unsigned=jdbc.queryForObject("""
              select exists(select 1 from encounter_notes where tenant_id=? and facility_id=? and encounter_id=? and status='DRAFT')
              """,Boolean.class,tenant(),facilityId,encounterId);
            if(Boolean.TRUE.equals(unsigned)) throw new IllegalStateException("Sign or remove draft notes before completing the encounter");
        }
        if(target.equals("CANCELLED")&&(!StringUtils.hasText(in.reason())||in.reason().trim().length()<5))
            throw new IllegalArgumentException("A specific encounter cancellation reason is required");
        UUID cancellationActor=target.equals("CANCELLED")?actor():null;
        jdbc.update("""
          update encounters set status=?,ended_at=case when ? in ('COMPLETED','CANCELLED') then now() else null end,
            cancellation_reason=case when ?='CANCELLED' then ? else null end,
            cancelled_by=case when ?='CANCELLED' then ? else null end,
            cancelled_at=case when ?='CANCELLED' then now() else null end
           where tenant_id=? and facility_id=? and id=?
          """,target,target,target,target.equals("CANCELLED")?in.reason().trim():null,
          target,cancellationActor,target,tenant(),facilityId,encounterId);
        if(target.equals("CANCELLED")) {
            UUID queueId=(UUID)row.get("queue_ticket_id");
            if(queueId!=null) {
                Map<String,Object> queueRow=lockRow("queue_tickets",facilityId,queueId);
                if(Set.of("WAITING","CALLED","IN_SERVICE").contains(String.valueOf(queueRow.get("status"))))
                    jdbc.update("""
                      update queue_tickets set status='CANCELLED',completed_at=now(),cancellation_reason=?
                       where tenant_id=? and facility_id=? and id=?
                      """,in.reason().trim(),tenant(),facilityId,queueId);
            }
            UUID appointmentId=(UUID)row.get("appointment_id");
            if(appointmentId!=null) {
                Map<String,Object> appointmentRow=lockRow("appointments",facilityId,appointmentId);
                if(Set.of("CHECKED_IN","IN_SERVICE").contains(String.valueOf(appointmentRow.get("status"))))
                    jdbc.update("""
                      update appointments set status='CANCELLED',cancellation_reason=?,updated_at=now()
                       where tenant_id=? and facility_id=? and id=?
                      """,in.reason().trim(),tenant(),facilityId,appointmentId);
            }
        }
        if(target.equals("COMPLETED")) {
            Integer signedNotes=jdbc.queryForObject("""
              select count(*) from encounter_notes where tenant_id=? and facility_id=? and encounter_id=? and status in ('SIGNED','AMENDED')
              """,Integer.class,tenant(),facilityId,encounterId);
            if(signedNotes==null||signedNotes==0) throw new IllegalStateException("At least one signed clinical note is required to complete an encounter");
            UUID queueId=(UUID)row.get("queue_ticket_id");
            if(queueId!=null) {
                Map<String,Object> queueRow=lockRow("queue_tickets",facilityId,queueId);
                if("IN_SERVICE".equals(queueRow.get("status"))) {
                    jdbc.update("update queue_tickets set status='COMPLETED',completed_at=now() where tenant_id=? and facility_id=? and id=?",
                      tenant(),facilityId,queueId);
                }
            }
            UUID appointmentId=(UUID)row.get("appointment_id");
            if(appointmentId!=null) {
                Map<String,Object> appointmentRow=lockRow("appointments",facilityId,appointmentId);
                if("IN_SERVICE".equals(appointmentRow.get("status"))) {
                    jdbc.update("update appointments set status='COMPLETED',updated_at=now() where tenant_id=? and facility_id=? and id=?",
                      tenant(),facilityId,appointmentId);
                }
            }
        }
        audit.record("encounter."+target.toLowerCase(Locale.ROOT),"encounter",encounterId.toString(),
            AuditEventService.Outcome.SUCCESS,target.equals("CANCELLED")?"CANCELLATION_REASON_RECORDED":null,null,facilityId,
            target.equals("CANCELLED")?Map.of("from",current,"to",target,"reason",in.reason().trim()):Map.of("from",current,"to",target));
    }

    @Transactional
    public UUID saveNote(UUID facilityId, UUID encounterId, NoteInput in) {
        require(facilityId,in.amendsNoteId()==null?"encounter.document":"encounter.amend");
        Map<String,Object> encounter=lockRow("encounters",facilityId,encounterId);
        requirePatientAccess(facilityId,(UUID)encounter.get("patient_id"));
        if(!Set.of("OPEN","IN_PROGRESS").contains(String.valueOf(encounter.get("status"))))
            throw new IllegalStateException("Clinical notes can only be added to an active encounter");
        if(!StringUtils.hasText(in.content())||in.content().trim().length()>50000)
            throw new IllegalArgumentException("Clinical note content must contain 1–50,000 characters");
        String type=oneOf(in.noteType(),"HISTORY","EXAMINATION","ASSESSMENT","PLAN","PROGRESS","DISCHARGE");
        Integer version=jdbc.queryForObject("select coalesce(max(version_number),0)+1 from encounter_notes where tenant_id=? and encounter_id=? and note_type=?",
            Integer.class,tenant(),encounterId,type);
        if(in.amendsNoteId()!=null) {
            Map<String,Object> old=jdbc.queryForMap("select status,note_type,version_number from encounter_notes where tenant_id=? and facility_id=? and encounter_id=? and id=? for update",
                tenant(),facilityId,encounterId,in.amendsNoteId());
            if(!Set.of("SIGNED","AMENDED").contains(String.valueOf(old.get("status"))))
                throw new IllegalArgumentException("Only signed clinical content can be amended");
            if(!type.equals(old.get("note_type")))
                throw new IllegalArgumentException("An amendment must preserve the original clinical note type");
            Integer latestVersion=jdbc.queryForObject("select max(version_number) from encounter_notes where tenant_id=? and facility_id=? and encounter_id=? and note_type=?",
                Integer.class,tenant(),facilityId,encounterId,type);
            if(latestVersion==null||((Number)old.get("version_number")).intValue()!=latestVersion)
                throw new IllegalStateException("Amend the latest signed note version to preserve a single amendment chain");
            if(!StringUtils.hasText(in.amendmentReason())||in.amendmentReason().trim().length()<5)
                throw new IllegalArgumentException("A specific amendment reason is required");
        }
        UUID id=jdbc.queryForObject("""
          insert into encounter_notes(tenant_id,facility_id,encounter_id,note_type,version_number,
            status,content,created_by,amends_note_id,amendment_reason)
          values(?,?,?,?,?,'DRAFT',?,?,?,?) returning id
          """,UUID.class,tenant(),facilityId,encounterId,type,version,in.content().trim(),actor(),
          in.amendsNoteId(),clean(in.amendmentReason()));
        audit.record(in.amendsNoteId()==null?"encounter.note.drafted":"encounter.note.amendment_drafted",
            "encounter_note",id.toString(),AuditEventService.Outcome.SUCCESS,
            in.amendsNoteId()==null?null:"AMENDMENT_REASON_RECORDED",null,facilityId,
            Map.of("note_type",type,"version",version));
        return id;
    }

    @Transactional
    public void signNote(UUID facilityId, UUID encounterId, UUID noteId) {
        require(facilityId,"encounter.sign");
        Map<String,Object> encounter=lockRow("encounters",facilityId,encounterId);
        requirePatientAccess(facilityId,(UUID)encounter.get("patient_id"));
        Map<String,Object> note=jdbc.queryForMap("""
          select status,amends_note_id,note_type,version_number from encounter_notes
           where tenant_id=? and facility_id=? and encounter_id=? and id=? for update
          """,tenant(),facilityId,encounterId,noteId);
        if(!"DRAFT".equals(note.get("status"))) throw new IllegalStateException("Only draft notes can be signed");
        String status=note.get("amends_note_id")==null?"SIGNED":"AMENDED";
        int changed=jdbc.update("""
          update encounter_notes set status=?,signed_by=?,signed_at=now()
           where tenant_id=? and facility_id=? and encounter_id=? and id=? and status='DRAFT'
          """,status,actor(),tenant(),facilityId,encounterId,noteId);
        if(changed!=1) throw new IllegalStateException("Clinical note changed concurrently");
        audit.record("encounter.note."+status.toLowerCase(Locale.ROOT),"encounter_note",noteId.toString(),
            AuditEventService.Outcome.SUCCESS,status.equals("AMENDED")?"AMENDMENT_SIGNED":null,null,facilityId,
            Map.of("note_type",note.get("note_type"),"version",note.get("version_number")));
    }

    @Transactional
    public UUID addDiagnosis(UUID facilityId, UUID encounterId, DiagnosisInput in) {
        require(facilityId,"encounter.document");
        Map<String,Object> encounter=lockRow("encounters",facilityId,encounterId);
        requirePatientAccess(facilityId,(UUID)encounter.get("patient_id"));
        if(!Set.of("OPEN","IN_PROGRESS").contains(String.valueOf(encounter.get("status"))))
            throw new IllegalStateException("Diagnoses cannot be added to a closed encounter");
        UUID id=jdbc.queryForObject("""
          insert into encounter_diagnoses(tenant_id,facility_id,encounter_id,code_system,code,
            display_text,diagnosis_type,recorded_by)
          values(?,?,?,?,?,?,?,?) returning id
          """,UUID.class,tenant(),facilityId,encounterId,in.codeSystem().trim().toUpperCase(Locale.ROOT),
          in.code().trim().toUpperCase(Locale.ROOT),in.displayText().trim(),
          oneOf(in.diagnosisType(),"PRIMARY","SECONDARY","DIFFERENTIAL"),actor());
        audit.record("encounter.diagnosis.recorded","encounter_diagnosis",id.toString(),
            AuditEventService.Outcome.SUCCESS,null,null,facilityId,Map.of("code_system",in.codeSystem()));
        return id;
    }

    @Transactional
    public List<Map<String,Object>> encounters(UUID facilityId, UUID patientId) {
        require(facilityId,"encounter.read");
        List<Map<String,Object>> rows=jdbc.queryForList("""
          select e.id,e.patient_id,e.appointment_id,e.queue_ticket_id,e.encounter_number,e.encounter_type,
            e.status,e.started_at,e.ended_at,e.attending_user_id from encounters e
           join patient_facility_access pfa on pfa.tenant_id=e.tenant_id and pfa.facility_id=e.facility_id
             and pfa.patient_id=e.patient_id and pfa.access_status='ACTIVE'
          where e.tenant_id=? and e.facility_id=? and (? is null or e.patient_id=?)
           order by e.started_at desc limit 200
          """,tenant(),facilityId,patientId,patientId);
        auditRead("outpatient.encounters.read","encounter",facilityId,rows.size());
        return rows;
    }

    @Transactional
    public List<Map<String,Object>> notes(UUID facilityId, UUID encounterId) {
        require(facilityId,"encounter.read");
        List<Map<String,Object>> rows=jdbc.queryForList("""
          select n.id,n.note_type,n.version_number,n.status,n.content,n.created_by,n.signed_by,n.signed_at,
            n.amends_note_id,n.amendment_reason,n.created_at
           from encounter_notes n join encounters e on e.tenant_id=n.tenant_id and e.facility_id=n.facility_id and e.id=n.encounter_id
           join patient_facility_access pfa on pfa.tenant_id=e.tenant_id and pfa.facility_id=e.facility_id
             and pfa.patient_id=e.patient_id and pfa.access_status='ACTIVE'
          where n.tenant_id=? and n.facility_id=? and n.encounter_id=?
          order by n.note_type,n.version_number
          """,tenant(),facilityId,encounterId);
        auditRead("outpatient.clinical_notes.read","encounter_note",facilityId,rows.size());
        return rows;
    }

    @Transactional
    public List<Map<String,Object>> diagnoses(UUID facilityId, UUID encounterId) {
        require(facilityId,"encounter.read");
        List<Map<String,Object>> rows=jdbc.queryForList("""
          select d.id,d.code_system,d.code,d.display_text,d.diagnosis_type,d.clinical_status,d.recorded_by,d.recorded_at
           from encounter_diagnoses d join encounters e on e.tenant_id=d.tenant_id and e.facility_id=d.facility_id and e.id=d.encounter_id
           join patient_facility_access pfa on pfa.tenant_id=e.tenant_id and pfa.facility_id=e.facility_id
             and pfa.patient_id=e.patient_id and pfa.access_status='ACTIVE'
          where d.tenant_id=? and d.facility_id=? and d.encounter_id=?
          order by d.recorded_at
          """,tenant(),facilityId,encounterId);
        auditRead("outpatient.diagnoses.read","encounter_diagnosis",facilityId,rows.size());
        return rows;
    }

    @Transactional
    public UUID createOrder(UUID facilityId, UUID encounterId, OrderInput in) {
        require(facilityId,"order.create");
        Map<String,Object> encounter=lockRow("encounters",facilityId,encounterId);
        requirePatientAccess(facilityId,(UUID)encounter.get("patient_id"));
        if(!Set.of("OPEN","IN_PROGRESS").contains(String.valueOf(encounter.get("status"))))
            throw new IllegalStateException("Orders require an active encounter");
        Map<String,Object> service=jdbc.queryForMap("""
          select s.id,s.display_name,s.is_active,v.id as service_version_id
             from service_catalog s
             join lateral (select id from service_catalog_versions v
               where v.tenant_id=s.tenant_id and v.facility_id=s.facility_id and v.service_id=s.id
                 and v.effective_until is null order by version_number desc limit 1) v on true
            where s.tenant_id=? and s.facility_id=? and s.id=?
          """,tenant(),facilityId,in.serviceId());
        if(!Boolean.TRUE.equals(service.get("is_active"))) throw new IllegalStateException("Service is inactive");
        UUID id=jdbc.queryForObject("""
          insert into clinical_orders(tenant_id,facility_id,encounter_id,patient_id,service_id,service_version_id,
            order_number,status,priority_code,clinical_indication,ordered_by)
          values(?,?,?,?,?,?,?,'REQUESTED',?,?,?) returning id
          """,UUID.class,tenant(),facilityId,encounterId,encounter.get("patient_id"),in.serviceId(),service.get("service_version_id"),
          nextNumber(facilityId,"ORD"),oneOf(in.priorityCode()==null?"ROUTINE":in.priorityCode(),"ROUTINE","URGENT","STAT"),
          clean(in.clinicalIndication()),actor());
        audit.record("order.requested","clinical_order",id.toString(),AuditEventService.Outcome.SUCCESS,
            null,null,facilityId,Map.of("service_id",in.serviceId().toString()));
        return id;
    }

    @Transactional
    public void transitionOrder(UUID facilityId, UUID orderId, OrderTransition in) {
        String requested=in.status()==null?"":in.status().trim().toUpperCase(Locale.ROOT);
        String target=oneOf(requested,"AUTHORIZED","SCHEDULED","IN_PROGRESS","COMPLETED","CANCELLED","REJECTED");
        String permission=switch(target) {
            case "AUTHORIZED" -> "order.authorize";
            case "SCHEDULED" -> "order.schedule";
            case "IN_PROGRESS" -> "order.start";
            case "COMPLETED" -> "order.complete";
            case "CANCELLED" -> "order.cancel";
            case "REJECTED" -> "order.reject";
            default -> throw new IllegalArgumentException("Unsupported order transition");
        };
        require(facilityId,permission);
        Map<String,Object> order=lockRow("clinical_orders",facilityId,orderId);
        requirePatientAccess(facilityId,(UUID)order.get("patient_id"));
        String current=String.valueOf(order.get("status"));
        if(!orderTransitionAllowed(current,target)) throw new IllegalStateException("Invalid order transition "+current+" -> "+target);
        if(target.equals("IN_PROGRESS")) enforcePrepaidGate(facilityId,orderId);
        if(Set.of("CANCELLED","REJECTED").contains(target)&&(!StringUtils.hasText(in.reason())||in.reason().trim().length()<5))
            throw new IllegalArgumentException("A specific reason is required to cancel or reject an order");
        UUID actor=actor();
        jdbc.update("""
          update clinical_orders set status=?,authorized_by=case when ?='AUTHORIZED' then ? else authorized_by end,
            completed_at=case when ?='COMPLETED' then now() else completed_at end,
            cancelled_at=case when ?='CANCELLED' then now() else cancelled_at end,
            cancellation_reason=case when ? in ('CANCELLED','REJECTED') then ? else cancellation_reason end
           where tenant_id=? and facility_id=? and id=?
          """,target,target,actor,target,target,target,in.reason(),tenant(),facilityId,orderId);
        audit.record("order."+target.toLowerCase(Locale.ROOT),"clinical_order",orderId.toString(),
            AuditEventService.Outcome.SUCCESS,target.equals("CANCELLED")?"CANCELLATION_REASON":null,null,facilityId,
            Map.of("from",current,"to",target));
    }

    @Transactional
    public List<Map<String,Object>> orders(UUID facilityId, UUID encounterId) {
        require(facilityId,"order.read");
        List<Map<String,Object>> rows=jdbc.queryForList("""
          select o.id,o.order_number,o.encounter_id,o.patient_id,o.service_id,v.service_code,
            v.display_name,o.service_version_id,v.version_number,v.default_price,v.currency,v.billing_policy,
            o.status,o.priority_code,o.clinical_indication,o.ordered_at,o.completed_at
           from clinical_orders o join service_catalog_versions v
             on v.tenant_id=o.tenant_id and v.facility_id=o.facility_id
            and v.service_id=o.service_id and v.id=o.service_version_id
           join patient_facility_access pfa on pfa.tenant_id=o.tenant_id and pfa.facility_id=o.facility_id
             and pfa.patient_id=o.patient_id and pfa.access_status='ACTIVE'
          where o.tenant_id=? and o.facility_id=? and (? is null or o.encounter_id=?)
          order by o.ordered_at desc limit 300
          """,tenant(),facilityId,encounterId,encounterId);
        auditRead("outpatient.orders.read","clinical_order",facilityId,rows.size());
        return rows;
    }

    @Transactional
    public UUID createInvoice(UUID facilityId, InvoiceInput in) {
        require(facilityId,"billing.manage");
        requirePatientAccess(facilityId,in.patientId());
        if(in.lines()==null||in.lines().isEmpty()||in.lines().size()>100)
            throw new IllegalArgumentException("An invoice must contain 1–100 lines");
        UUID tenant=tenant(),actor=actor();
        String currency="RWF";
        List<Map<String,Object>> facilityPolicy=jdbc.queryForList("""
          select allow_postpaid_override,currency from facility_billing_policies
           where tenant_id=? and facility_id=?
          """,tenant,facilityId);
        boolean allowOverride=!facilityPolicy.isEmpty()&&Boolean.TRUE.equals(facilityPolicy.get(0).get("allow_postpaid_override"));
        if(!facilityPolicy.isEmpty()){currency=String.valueOf(facilityPolicy.get(0).get("currency"));}
        List<Map<String,Object>> serviceRows=new ArrayList<>();
        boolean serviceRequiresPrepaid=false;
        int priceOverrideCount=0;
        for(InvoiceLineInput line:in.lines()) {
            if(line.unitPrice()!=null) {
                if(!authorization.hasPermission(facilityId,"catalog.manage"))
                    throw new org.springframework.security.access.AccessDeniedException("Tariff override requires catalog.manage");
                if(!StringUtils.hasText(line.priceOverrideReason())||line.priceOverrideReason().trim().length()<5)
                    throw new IllegalArgumentException("A specific tariff override reason is required");
                priceOverrideCount++;
            }
            Map<String,Object> service=jdbc.queryForMap("""
              select s.display_name,s.default_price,s.currency,s.billing_policy,s.is_active,s.requires_order,
                v.id as service_version_id,v.version_number
               from service_catalog s
               join lateral (select id,version_number from service_catalog_versions v
                 where v.tenant_id=s.tenant_id and v.facility_id=s.facility_id and v.service_id=s.id
                   and v.effective_until is null order by version_number desc limit 1) v on true
              where s.tenant_id=? and s.facility_id=? and s.id=?
              """,tenant,facilityId,line.serviceId());
            if(!Boolean.TRUE.equals(service.get("is_active"))) throw new IllegalStateException("Cannot invoice an inactive service");
            if(Boolean.TRUE.equals(service.get("requires_order"))&&line.orderId()==null)
                throw new IllegalArgumentException("This catalog service requires a linked clinical order");
            if(line.orderId()!=null) {
                Map<String,Object> order=lockRow("clinical_orders",facilityId,line.orderId());
                if(!Objects.equals(order.get("patient_id"),in.patientId())||!Objects.equals(order.get("service_id"),line.serviceId())
                  ||(in.encounterId()!=null&&!Objects.equals(order.get("encounter_id"),in.encounterId())))
                    throw new IllegalArgumentException("Invoice order, encounter, service and patient must match");
                if(Set.of("CANCELLED","REJECTED").contains(String.valueOf(order.get("status"))))
                    throw new IllegalStateException("A cancelled or rejected clinical order cannot be invoiced");
                Map<String,Object> orderedVersion=jdbc.queryForMap("""
                  select id,display_name,default_price,currency,billing_policy,requires_order
                    from service_catalog_versions
                   where tenant_id=? and facility_id=? and service_id=? and id=?
                  """,tenant,facilityId,line.serviceId(),order.get("service_version_id"));
                service.putAll(orderedVersion);
                service.put("service_version_id",orderedVersion.get("id"));
            }
            if(!currency.equals(String.valueOf(service.get("currency")))) throw new IllegalArgumentException("Service and facility billing currencies must match");
            serviceRequiresPrepaid|="PREPAID".equals(service.get("billing_policy"));
            serviceRows.add(service);
        }
        String effectiveDefault=serviceRequiresPrepaid?"PREPAID":"POSTPAID";
        String selected=StringUtils.hasText(in.billingPolicy())?oneOf(in.billingPolicy(),"PREPAID","POSTPAID"):effectiveDefault;
        if(!selected.equals(effectiveDefault)) {
            boolean downgradesPrepaid=effectiveDefault.equals("PREPAID")&&selected.equals("POSTPAID");
            if(!authorization.hasPermission(facilityId,"billing.policy.manage")||(downgradesPrepaid&&!allowOverride))
                throw new org.springframework.security.access.AccessDeniedException("Billing policy override is not permitted");
        }
        if(in.encounterId()!=null) {
            Map<String,Object> enc=lockRow("encounters",facilityId,in.encounterId());
            if(!Objects.equals(enc.get("patient_id"),in.patientId())) throw new IllegalArgumentException("Encounter belongs to another patient");
        }
        UUID invoice=jdbc.queryForObject("""
          insert into invoices(tenant_id,facility_id,patient_id,encounter_id,invoice_number,status,
            billing_policy,currency,created_by)
          values(?,?,?,?,?,'DRAFT',?,?,?) returning id
          """,UUID.class,tenant,facilityId,in.patientId(),in.encounterId(),nextNumber(facilityId,"INV"),selected,currency,actor);
        BigDecimal total=BigDecimal.ZERO;
        for(int lineIndex=0;lineIndex<in.lines().size();lineIndex++) {
            InvoiceLineInput line=in.lines().get(lineIndex);
            if(line.quantity()==null||line.quantity().signum()<=0||line.quantity().compareTo(new BigDecimal("100000"))>0)
                throw new IllegalArgumentException("Invoice line quantity must be positive and bounded");
            Map<String,Object> service=serviceRows.get(lineIndex);
            BigDecimal price=line.unitPrice()==null?(BigDecimal)service.get("default_price"):line.unitPrice();
            if(price.signum()<0||price.compareTo(new BigDecimal("100000000"))>0) throw new IllegalArgumentException("Invalid invoice unit price");
            BigDecimal lineTotal=price.multiply(line.quantity()).setScale(2,RoundingMode.HALF_UP);
            total=total.add(lineTotal);
            jdbc.update("""
              insert into invoice_lines(tenant_id,invoice_id,service_id,service_version_id,order_id,description,quantity,unit_price,line_total,
                price_override_reason,price_overridden_by)
              values(?,?,?,?,?,?,?,?,?,?,?)
              """,tenant,invoice,line.serviceId(),service.get("service_version_id"),line.orderId(),
              String.valueOf(service.get("display_name")),line.quantity(),price.setScale(2,RoundingMode.HALF_UP),lineTotal,
              line.unitPrice()==null?null:line.priceOverrideReason().trim(),line.unitPrice()==null?null:actor);
        }
        jdbc.update("update invoices set subtotal=?,total=?,updated_at=now() where tenant_id=? and id=?",
            total,total,tenant,invoice);
        audit.record("invoice.drafted","invoice",invoice.toString(),AuditEventService.Outcome.SUCCESS,
            null,null,facilityId,Map.of("line_count",in.lines().size(),"billing_policy",selected,"price_override_count",priceOverrideCount));
        return invoice;
    }

    @Transactional
    public void issueInvoice(UUID facilityId, UUID invoiceId) {
        require(facilityId,"billing.manage");
        Map<String,Object> invoice=lockRow("invoices",facilityId,invoiceId);
        requirePatientAccess(facilityId,(UUID)invoice.get("patient_id"));
        if(!"DRAFT".equals(invoice.get("status"))) throw new IllegalStateException("Only draft invoices can be issued");
        Integer lines=jdbc.queryForObject("select count(*) from invoice_lines where tenant_id=? and invoice_id=?",
            Integer.class,tenant(),invoiceId);
        if(lines==null||lines==0) throw new IllegalStateException("An invoice needs at least one line");
        jdbc.update("update invoices set status='ISSUED',issued_at=now(),updated_at=now() where tenant_id=? and facility_id=? and id=?",
            tenant(),facilityId,invoiceId);
        audit.record("invoice.issued","invoice",invoiceId.toString(),AuditEventService.Outcome.SUCCESS,
            null,null,facilityId,Map.of("total",invoice.get("total"),"billing_policy",invoice.get("billing_policy")));
    }

    @Transactional
    public void voidInvoice(UUID facilityId,UUID invoiceId,String reason) {
        require(facilityId,"billing.manage");
        if(!StringUtils.hasText(reason)||reason.trim().length()<5)
            throw new IllegalArgumentException("A specific invoice void reason is required");
        Map<String,Object> invoice=lockRow("invoices",facilityId,invoiceId);
        requirePatientAccess(facilityId,(UUID)invoice.get("patient_id"));
        if(!Set.of("DRAFT","ISSUED").contains(String.valueOf(invoice.get("status"))))
            throw new IllegalStateException("Only draft or unpaid issued invoices can be voided");
        if(((BigDecimal)invoice.get("amount_paid")).signum()>0)
            throw new IllegalStateException("An invoice with any collected amount cannot be voided; reconcile or refund its payment");
        Integer payments=jdbc.queryForObject("""
          select count(*) from payments where tenant_id=? and facility_id=? and invoice_id=?
          """,Integer.class,tenant(),facilityId,invoiceId);
        if(payments!=null&&payments>0)
            throw new IllegalStateException("An invoice with payment ledger entries cannot be voided");
        jdbc.update("""
          update invoices set status='VOID',voided_by=?,voided_at=now(),void_reason=?,updated_at=now()
           where tenant_id=? and facility_id=? and id=? and status in ('DRAFT','ISSUED')
          """,actor(),reason.trim(),tenant(),facilityId,invoiceId);
        audit.record("invoice.voided","invoice",invoiceId.toString(),AuditEventService.Outcome.SUCCESS,
          "VOID_REASON_RECORDED",null,facilityId,Map.of("reason",reason.trim(),"invoice_number",invoice.get("invoice_number")));
    }

    @Transactional
    public List<Map<String,Object>> invoices(UUID facilityId, UUID patientId) {
        require(facilityId,"billing.read");
        List<Map<String,Object>> rows=jdbc.queryForList("""
          select i.id,i.patient_id,i.encounter_id,i.invoice_number,i.status,i.billing_policy,i.currency,
            i.subtotal,i.tax_total,i.total,i.amount_paid,i.issued_at,i.due_at,i.created_at
           from invoices i join patient_facility_access pfa
             on pfa.tenant_id=i.tenant_id and pfa.facility_id=i.facility_id
            and pfa.patient_id=i.patient_id and pfa.access_status='ACTIVE'
          where i.tenant_id=? and i.facility_id=? and (? is null or i.patient_id=?)
          order by created_at desc limit 300
          """,tenant(),facilityId,patientId,patientId);
        auditRead("outpatient.invoices.read","invoice",facilityId,rows.size());
        return rows;
    }

    @Transactional
    public List<Map<String,Object>> invoiceLines(UUID facilityId,UUID invoiceId) {
        require(facilityId,"billing.read");
        List<Map<String,Object>> rows=jdbc.queryForList("""
          select l.id,l.service_id,l.service_version_id,v.version_number,v.service_code,
            l.order_id,l.description,l.quantity,l.unit_price,l.line_total,
            l.price_override_reason,l.price_overridden_by
           from invoice_lines l join invoices i
             on i.tenant_id=l.tenant_id and i.facility_id=? and i.id=l.invoice_id
           join patient_facility_access pfa on pfa.tenant_id=i.tenant_id and pfa.facility_id=i.facility_id
             and pfa.patient_id=i.patient_id and pfa.access_status='ACTIVE'
           left join service_catalog_versions v on v.tenant_id=l.tenant_id
             and v.service_id=l.service_id and v.id=l.service_version_id
          where l.tenant_id=? and l.invoice_id=?
          order by l.created_at,l.id
          """,facilityId,tenant(),invoiceId);
        auditRead("outpatient.invoice_lines.read","invoice_line",facilityId,rows.size());
        return rows;
    }

    @Transactional
    public PaymentResult collectPayment(UUID facilityId, UUID invoiceId, PaymentInput in) {
        require(facilityId,"payment.collect");
        if(in.amount()==null||in.amount().signum()<=0||in.amount().scale()>2||
           !StringUtils.hasText(in.idempotencyKey())||in.idempotencyKey().length()>120)
            throw new IllegalArgumentException("A positive amount with at most two decimals and an idempotency key is required");
        String method=oneOf(in.method(),"CASH","BANK_TRANSFER","CARD","MOBILE_MONEY","OTHER");
        UUID tenant=tenant();
        lockIdempotency(tenant,"payment",in.idempotencyKey().trim());
        List<Map<String,Object>> existing=jdbc.queryForList("""
          select p.id,p.invoice_id,p.amount,p.method,p.currency,p.external_reference,p.payment_number,r.receipt_number
            from payments p join invoices i on i.tenant_id=p.tenant_id and i.facility_id=p.facility_id and i.id=p.invoice_id
             join patient_facility_access pfa on pfa.tenant_id=i.tenant_id and pfa.facility_id=i.facility_id
               and pfa.patient_id=i.patient_id and pfa.access_status='ACTIVE'
             left join payment_receipts r on r.tenant_id=p.tenant_id and r.payment_id=p.id
           where p.tenant_id=? and p.facility_id=? and p.idempotency_key=?
          """,tenant,facilityId,in.idempotencyKey().trim());
        if(!existing.isEmpty()) {
            Map<String,Object> old=existing.get(0);
            if(!old.get("invoice_id").equals(invoiceId)||((BigDecimal)old.get("amount")).compareTo(in.amount())!=0||
              !old.get("method").equals(method)||!old.get("currency").equals(currency(in.currency()==null?String.valueOf(old.get("currency")):in.currency()))||
              !Objects.equals(old.get("external_reference"),clean(in.externalReference())))
                throw new IllegalStateException("Idempotency key was already used for a different payment");
            return new PaymentResult((UUID)old.get("id"),String.valueOf(old.get("payment_number")),
                old.get("receipt_number")==null?null:String.valueOf(old.get("receipt_number")),true);
        }
        Map<String,Object> invoice=lockRow("invoices",facilityId,invoiceId);
        requirePatientAccess(facilityId,(UUID)invoice.get("patient_id"));
        if(!Set.of("ISSUED","PARTIALLY_PAID").contains(String.valueOf(invoice.get("status"))))
            throw new IllegalStateException("Only issued, unpaid invoices can accept payment");
        if(!Objects.equals(invoice.get("currency"),currency(in.currency()==null?String.valueOf(invoice.get("currency")):in.currency())))
            throw new IllegalArgumentException("Payment currency must match the invoice currency");
        BigDecimal total=(BigDecimal)invoice.get("total");
        BigDecimal paid=(BigDecimal)invoice.get("amount_paid");
        if(in.amount().compareTo(total.subtract(paid))>0) throw new IllegalArgumentException("Payment exceeds the outstanding invoice balance");
        UUID actor=actor();
        String number=nextNumber(facilityId,"PAY");
        UUID payment=jdbc.queryForObject("""
          insert into payments(tenant_id,facility_id,invoice_id,payment_number,method,status,
            amount,currency,external_reference,idempotency_key,received_by)
          values(?,?,?,?,?,'POSTED',?,?,?,?,?) returning id
          """,UUID.class,tenant,facilityId,invoiceId,number,method,in.amount().setScale(2,RoundingMode.UNNECESSARY),
          invoice.get("currency"),clean(in.externalReference()),in.idempotencyKey().trim(),actor);
        BigDecimal newPaid=paid.add(in.amount()).setScale(2,RoundingMode.HALF_UP);
        String invoiceStatus=newPaid.compareTo(total)>=0?"PAID":"PARTIALLY_PAID";
        jdbc.update("update invoices set amount_paid=?,status=?,updated_at=now() where tenant_id=? and facility_id=? and id=?",
            newPaid,invoiceStatus,tenant,facilityId,invoiceId);
        String receiptNumber=nextNumber(facilityId,"RCT");
        jdbc.update("""
          insert into payment_receipts(tenant_id,facility_id,payment_id,receipt_number,issued_by,receipt_snapshot)
          values(?,?,?,?,?,jsonb_build_object('invoice_number',?,'payment_number',?,'amount',?,'currency',?,'method',?,'patient_id',?))
          """,tenant,facilityId,payment,receiptNumber,actor,invoice.get("invoice_number"),number,in.amount(),
          invoice.get("currency"),method,invoice.get("patient_id"));
        audit.record("payment.collected","payment",payment.toString(),AuditEventService.Outcome.SUCCESS,
            null,null,facilityId,Map.of("amount",in.amount(),"currency",invoice.get("currency"),"method",method));
        return new PaymentResult(payment,number,receiptNumber,false);
    }

    @Transactional
    public List<Map<String,Object>> invoicePayments(UUID facilityId, UUID invoiceId) {
        require(facilityId,"billing.read");
        List<Map<String,Object>> rows=jdbc.queryForList("""
          select p.id,p.payment_number,p.amount,p.currency,p.method,p.status,p.external_reference,
            p.received_at,r.receipt_number,
            coalesce((select sum(pr.amount) from payment_refunds pr where pr.tenant_id=p.tenant_id and pr.payment_id=p.id),0) as refunded_amount
           from payments p join invoices i on i.tenant_id=p.tenant_id and i.facility_id=p.facility_id and i.id=p.invoice_id
           join patient_facility_access pfa on pfa.tenant_id=i.tenant_id and pfa.facility_id=i.facility_id
             and pfa.patient_id=i.patient_id and pfa.access_status='ACTIVE'
           left join payment_receipts r on r.tenant_id=p.tenant_id and r.facility_id=p.facility_id and r.payment_id=p.id
          where p.tenant_id=? and p.facility_id=? and p.invoice_id=?
          order by p.received_at desc
          """,tenant(),facilityId,invoiceId);
        auditRead("outpatient.invoice_payments.read","payment",facilityId,rows.size());
        return rows;
    }

    @Transactional
    public RefundResult refundPayment(UUID facilityId,UUID paymentId,RefundInput in) {
        require(facilityId,"payment.reverse");
        if(in.amount()==null||in.amount().signum()<=0||in.amount().scale()>2||
          !StringUtils.hasText(in.reason())||in.reason().trim().length()<5||
          !StringUtils.hasText(in.idempotencyKey())||in.idempotencyKey().length()>120)
            throw new IllegalArgumentException("Refund requires a positive amount, reason and idempotency key");
        UUID tenant=tenant();
        lockIdempotency(tenant,"refund",in.idempotencyKey().trim());
        List<Map<String,Object>> existing=jdbc.queryForList("""
          select r.id,r.invoice_id,r.payment_id,r.amount,r.currency,r.reason,r.external_reference,r.refund_number,rr.receipt_number
            from payment_refunds r join patient_facility_access pfa
              on pfa.tenant_id=r.tenant_id and pfa.facility_id=r.facility_id
             and pfa.patient_id=(select patient_id from invoices i where i.tenant_id=r.tenant_id and i.id=r.invoice_id)
             and pfa.access_status='ACTIVE'
             left join payment_refund_receipts rr on rr.tenant_id=r.tenant_id and rr.refund_id=r.id
           where r.tenant_id=? and r.facility_id=? and r.idempotency_key=?
          """,tenant,facilityId,in.idempotencyKey().trim());
        if(!existing.isEmpty()) {
            Map<String,Object> old=existing.get(0);
            if(!Objects.equals(old.get("payment_id"),paymentId)||
              ((BigDecimal)old.get("amount")).compareTo(in.amount())!=0||
              !Objects.equals(old.get("reason"),in.reason().trim())||
              !Objects.equals(old.get("external_reference"),clean(in.externalReference()))||
              (in.currency()!=null&&!Objects.equals(old.get("currency"),currency(in.currency()))))
                throw new IllegalStateException("Refund idempotency key was already used for a different operation");
            return new RefundResult((UUID)old.get("id"),String.valueOf(old.get("refund_number")),
              old.get("receipt_number")==null?null:String.valueOf(old.get("receipt_number")),true);
        }
        Map<String,Object> payment=jdbc.queryForMap("""
          select id,invoice_id,payment_number,amount,currency,status from payments
           where tenant_id=? and facility_id=? and id=? for update
          """,tenant,facilityId,paymentId);
        if(!"POSTED".equals(payment.get("status"))) throw new IllegalStateException("Only a posted payment can be refunded");
        Map<String,Object> invoice=lockRow("invoices",facilityId,(UUID)payment.get("invoice_id"));
        requirePatientAccess(facilityId,(UUID)invoice.get("patient_id"));
        if(!Objects.equals(invoice.get("currency"),currency(in.currency()==null?String.valueOf(payment.get("currency")):in.currency())))
            throw new IllegalArgumentException("Refund currency must match the original payment");
        BigDecimal original=(BigDecimal)payment.get("amount");
        BigDecimal refunded=jdbc.queryForObject("select coalesce(sum(amount),0) from payment_refunds where tenant_id=? and payment_id=?",
            BigDecimal.class,tenant,paymentId);
        if(in.amount().compareTo(original.subtract(refunded))>0)
            throw new IllegalArgumentException("Refund exceeds the unrefunded payment amount");
        UUID actor=actor();
        String refundNumber=nextNumber(facilityId,"RFD");
        UUID refund=jdbc.queryForObject("""
          insert into payment_refunds(tenant_id,facility_id,invoice_id,payment_id,refund_number,
            amount,currency,reason,external_reference,idempotency_key,refunded_by)
          values(?,?,?,?,?,?,?,?,?,?,?) returning id
          """,UUID.class,tenant,facilityId,payment.get("invoice_id"),paymentId,refundNumber,
          in.amount().setScale(2,RoundingMode.UNNECESSARY),payment.get("currency"),in.reason().trim(),
          clean(in.externalReference()),in.idempotencyKey().trim(),actor);
        BigDecimal refundedAfter=refunded.add(in.amount()).setScale(2,RoundingMode.HALF_UP);
        if(refundedAfter.compareTo(original)==0) {
            jdbc.update("""
              update payments set status='REFUNDED',reversal_reason=?,reversed_by=?,reversed_at=now()
               where tenant_id=? and facility_id=? and id=? and status='POSTED'
              """,in.reason().trim(),actor,tenant,facilityId,paymentId);
        }
        BigDecimal collections=jdbc.queryForObject("""
          select coalesce(sum(amount),0) from payments
           where tenant_id=? and facility_id=? and invoice_id=? and status in ('POSTED','REFUNDED')
          """,BigDecimal.class,tenant,facilityId,payment.get("invoice_id"));
        BigDecimal totalRefunds=jdbc.queryForObject("""
          select coalesce(sum(amount),0) from payment_refunds
           where tenant_id=? and facility_id=? and invoice_id=?
          """,BigDecimal.class,tenant,facilityId,payment.get("invoice_id"));
        BigDecimal netPaid=collections.subtract(totalRefunds).setScale(2,RoundingMode.HALF_UP);
        BigDecimal invoiceTotal=(BigDecimal)invoice.get("total");
        String invoiceStatus=netPaid.signum()==0?"ISSUED":netPaid.compareTo(invoiceTotal)>=0?"PAID":"PARTIALLY_PAID";
        jdbc.update("update invoices set amount_paid=?,status=?,updated_at=now() where tenant_id=? and facility_id=? and id=?",
            netPaid,invoiceStatus,tenant,facilityId,payment.get("invoice_id"));
        String receiptNumber=nextNumber(facilityId,"RFR");
        jdbc.update("""
          insert into payment_refund_receipts(tenant_id,facility_id,refund_id,receipt_number,issued_by,receipt_snapshot)
          values(?,?,?,?,?,jsonb_build_object('invoice_number',?,'payment_number',?,'refund_number',?,
            'amount',?,'currency',?,'reason',?))
          """,tenant,facilityId,refund,receiptNumber,actor,invoice.get("invoice_number"),
          payment.get("payment_number"),refundNumber,in.amount(),payment.get("currency"),in.reason().trim());
        audit.record("payment.refunded","payment_refund",refund.toString(),AuditEventService.Outcome.SUCCESS,
          "REFUND_REASON_RECORDED",null,facilityId,Map.of("amount",in.amount(),"currency",payment.get("currency")));
        return new RefundResult(refund,refundNumber,receiptNumber,false);
    }

    @Transactional
    public List<Map<String,Object>> paymentRefunds(UUID facilityId,UUID paymentId) {
        require(facilityId,"billing.read");
        List<Map<String,Object>> rows=jdbc.queryForList("""
          select r.id,r.refund_number,r.amount,r.currency,r.reason,r.external_reference,r.refunded_at,
            rr.receipt_number
           from payment_refunds r left join payment_refund_receipts rr
             on rr.tenant_id=r.tenant_id and rr.facility_id=r.facility_id and rr.refund_id=r.id
          where r.tenant_id=? and r.facility_id=? and r.payment_id=? order by r.refunded_at
          """,tenant(),facilityId,paymentId);
        auditRead("outpatient.payment_refunds.read","payment_refund",facilityId,rows.size());
        return rows;
    }

    @Transactional
    public Map<String,Object> refundReceipt(UUID facilityId,UUID refundId) {
        require(facilityId,"billing.read");
        Map<String,Object> result=jdbc.queryForMap("""
          select r.receipt_number,r.issued_at,r.receipt_snapshot,p.payment_number,
            f.refund_number,f.amount,f.currency,f.reason,f.external_reference,f.refunded_at
           from payment_refund_receipts r join payment_refunds f
             on f.tenant_id=r.tenant_id and f.facility_id=r.facility_id and f.id=r.refund_id
           join payments p on p.tenant_id=f.tenant_id and p.facility_id=f.facility_id and p.id=f.payment_id
           join invoices i on i.tenant_id=f.tenant_id and i.facility_id=f.facility_id and i.id=f.invoice_id
           join patient_facility_access pfa on pfa.tenant_id=i.tenant_id and pfa.facility_id=i.facility_id
             and pfa.patient_id=i.patient_id and pfa.access_status='ACTIVE'
          where r.tenant_id=? and r.facility_id=? and f.id=?
          """,tenant(),facilityId,refundId);
        auditRead("outpatient.refund_receipt.read","payment_refund_receipt",facilityId,1);
        return result;
    }

    @Transactional
    public void reversePayment(UUID facilityId, UUID paymentId, PaymentReversal in) {
        require(facilityId,"payment.reverse");
        if(!StringUtils.hasText(in.reason())||in.reason().trim().length()<5) throw new IllegalArgumentException("A reversal/refund reason is required");
        String target=oneOf(in.status(),"REVERSED");
        Map<String,Object> payment=jdbc.queryForMap("""
          select id,invoice_id,amount,status from payments
           where tenant_id=? and facility_id=? and id=? for update
          """,tenant(),facilityId,paymentId);
        if(!"POSTED".equals(payment.get("status"))) throw new IllegalStateException("Only posted payments without refunds can be reversed");
        BigDecimal alreadyRefunded=jdbc.queryForObject("select coalesce(sum(amount),0) from payment_refunds where tenant_id=? and payment_id=?",
          BigDecimal.class,tenant(),paymentId);
        if(alreadyRefunded!=null&&alreadyRefunded.signum()>0)
            throw new IllegalStateException("A payment with refunds cannot be reversed; refund the remaining balance instead");
        jdbc.update("""
          update payments set status=?,reversal_reason=?,reversed_by=?,reversed_at=now()
           where tenant_id=? and facility_id=? and id=?
          """,target,in.reason().trim(),actor(),tenant(),facilityId,paymentId);
        UUID invoiceId=(UUID)payment.get("invoice_id");
        Map<String,Object> invoice=lockRow("invoices",facilityId,invoiceId);
        requirePatientAccess(facilityId,(UUID)invoice.get("patient_id"));
        BigDecimal remaining=jdbc.queryForObject("""
          select coalesce(sum(amount),0) from payments
           where tenant_id=? and facility_id=? and invoice_id=? and status in ('POSTED','REFUNDED')
          """,BigDecimal.class,tenant(),facilityId,invoiceId);
        BigDecimal refunded=jdbc.queryForObject("select coalesce(sum(amount),0) from payment_refunds where tenant_id=? and facility_id=? and invoice_id=?",
          BigDecimal.class,tenant(),facilityId,invoiceId);
        BigDecimal netPaid=remaining.subtract(refunded);
        BigDecimal total=(BigDecimal)invoice.get("total");
        String invoiceStatus=netPaid.signum()==0?"ISSUED":netPaid.compareTo(total)>=0?"PAID":"PARTIALLY_PAID";
        jdbc.update("update invoices set amount_paid=?,status=?,updated_at=now() where tenant_id=? and facility_id=? and id=?",
            netPaid,invoiceStatus,tenant(),facilityId,invoiceId);
        audit.record("payment."+target.toLowerCase(Locale.ROOT),"payment",paymentId.toString(),
            AuditEventService.Outcome.SUCCESS,"REASON_RECORDED",null,facilityId,
            Map.of("amount",payment.get("amount"),"reason",in.reason().trim()));
    }

    @Transactional
    public Map<String,Object> receipt(UUID facilityId, UUID paymentId) {
        require(facilityId,"billing.read");
        Map<String,Object> result=jdbc.queryForMap("""
          select r.receipt_number,r.issued_at,r.receipt_snapshot,p.payment_number,p.amount,p.currency,
            p.method,p.status,p.external_reference,i.invoice_number
           from payment_receipts r join payments p
             on p.tenant_id=r.tenant_id and p.facility_id=r.facility_id and p.id=r.payment_id
           join invoices i on i.tenant_id=p.tenant_id and i.facility_id=p.facility_id and i.id=p.invoice_id
          join patient_facility_access pfa on pfa.tenant_id=i.tenant_id and pfa.facility_id=i.facility_id
            and pfa.patient_id=i.patient_id and pfa.access_status='ACTIVE'
          where r.tenant_id=? and r.facility_id=? and p.id=?
          """,tenant(),facilityId,paymentId);
        auditRead("outpatient.receipt.read","payment_receipt",facilityId,1);
        return result;
    }

    @Transactional
    public Map<String,Object> reconciliation(UUID facilityId, OffsetDateTime from, OffsetDateTime to) {
        require(facilityId,"invoice.reconcile");
        range(from,to);
        Map<String,Object> totals=jdbc.queryForMap("""
          select count(*) filter(where i.status not in ('VOID','DRAFT')) as issued_invoices,
            coalesce(sum(i.total) filter(where i.status not in ('VOID','DRAFT')),0) as invoiced_total,
            coalesce(sum(i.amount_paid) filter(where i.status not in ('VOID','DRAFT')),0) as invoice_paid_total,
            (select coalesce(sum(p.amount),0) from payments p where p.tenant_id=?
              and p.facility_id=? and p.status in ('POSTED','REFUNDED') and p.received_at>=? and p.received_at<?)
              as posted_collection_total,
            (select coalesce(sum(r.amount),0) from payment_refunds r where r.tenant_id=?
              and r.facility_id=? and r.refunded_at>=? and r.refunded_at<?) as refund_total
           from invoices i where i.tenant_id=? and i.facility_id=?
             and i.created_at>=? and i.created_at<?
          """,tenant(),facilityId,from,to,tenant(),facilityId,from,to,tenant(),facilityId,from,to);
        totals.put("net_cash_received",((BigDecimal)totals.get("posted_collection_total")).subtract((BigDecimal)totals.get("refund_total")));
        List<Map<String,Object>> discrepancies=jdbc.queryForList("""
          select i.id,i.invoice_number,i.status,i.total,i.amount_paid,
            (select coalesce(sum(p.amount),0) from payments p where p.tenant_id=i.tenant_id
              and p.facility_id=i.facility_id and p.invoice_id=i.id and p.status in ('POSTED','REFUNDED')) as collections,
            (select coalesce(sum(r.amount),0) from payment_refunds r where r.tenant_id=i.tenant_id
              and r.facility_id=i.facility_id and r.invoice_id=i.id) as refunds
           from invoices i
          where i.tenant_id=? and i.facility_id=? and i.created_at>=? and i.created_at<?
            and i.amount_paid <>
              (select coalesce(sum(p.amount),0) from payments p where p.tenant_id=i.tenant_id
                and p.facility_id=i.facility_id and p.invoice_id=i.id and p.status in ('POSTED','REFUNDED'))
              -(select coalesce(sum(r.amount),0) from payment_refunds r where r.tenant_id=i.tenant_id
                and r.facility_id=i.facility_id and r.invoice_id=i.id)
          order by i.invoice_number
          """,tenant(),facilityId,from,to);
        Map<String,Object> result=Map.of("totals",totals,"discrepancies",discrepancies,"reconciled",discrepancies.isEmpty());
        auditRead("outpatient.reconciliation.read","invoice_reconciliation",facilityId,discrepancies.size());
        return result;
    }

    @Transactional
    public UUID createFollowUp(UUID facilityId, FollowUpInput in) {
        require(facilityId,"followup.manage");
        requirePatientAccess(facilityId,in.patientId());
        if(in.dueAt()==null||!StringUtils.hasText(in.taskType())||!StringUtils.hasText(in.instructions()))
            throw new IllegalArgumentException("Due date, task type and instructions are required");
        if(in.encounterId()!=null) {
            Map<String,Object> enc=lockRow("encounters",facilityId,in.encounterId());
            if(!Objects.equals(enc.get("patient_id"),in.patientId())) throw new IllegalArgumentException("Follow-up encounter belongs to another patient");
        }
        if(in.assignedTo()!=null) {
            Boolean member=jdbc.queryForObject("""
              select exists(select 1 from facility_memberships fm join tenant_memberships tm
                on tm.tenant_id=fm.tenant_id and tm.id=fm.membership_id
               where fm.tenant_id=? and fm.facility_id=? and tm.user_id=? and tm.membership_status='ACTIVE')
              """,Boolean.class,tenant(),facilityId,in.assignedTo());
            if(!Boolean.TRUE.equals(member)) throw new IllegalArgumentException("Follow-up assignee must be an active member of this facility");
        }
        UUID id=jdbc.queryForObject("""
          insert into follow_up_tasks(tenant_id,facility_id,patient_id,encounter_id,due_at,
            task_type,instructions,assigned_to,created_by)
          values(?,?,?,?,?,?,?,?,?) returning id
          """,UUID.class,tenant(),facilityId,in.patientId(),in.encounterId(),in.dueAt(),
          in.taskType().trim().toUpperCase(Locale.ROOT),in.instructions().trim(),in.assignedTo(),actor());
        audit.record("followup.created","follow_up_task",id.toString(),AuditEventService.Outcome.SUCCESS,
            null,null,facilityId,Map.of("task_type",in.taskType()));
        return id;
    }

    @Transactional
    public void transitionFollowUp(UUID facilityId, UUID taskId, FollowUpTransition in) {
        require(facilityId,"followup.manage");
        String target=oneOf(in.status(),"COMPLETED","CANCELLED");
        if(target.equals("CANCELLED")&&!StringUtils.hasText(in.note()))
            throw new IllegalArgumentException("A cancellation reason is required");
        Map<String,Object> row=lockRow("follow_up_tasks",facilityId,taskId);
        requirePatientAccess(facilityId,(UUID)row.get("patient_id"));
        String current=String.valueOf(row.get("status"));
        if(!Set.of("OPEN","OVERDUE").contains(current)) throw new IllegalStateException("Follow-up task is already closed");
        jdbc.update("""
          update follow_up_tasks set status=?,completed_at=case when ?='COMPLETED' then now() else completed_at end,
            completion_note=? where tenant_id=? and facility_id=? and id=?
          """,target,target,clean(in.note()),tenant(),facilityId,taskId);
        audit.record("followup."+target.toLowerCase(Locale.ROOT),"follow_up_task",taskId.toString(),
            AuditEventService.Outcome.SUCCESS,null,null,facilityId,Map.of());
    }

    @Transactional
    public List<Map<String,Object>> followUps(UUID facilityId, String status) {
        require(facilityId,"followup.manage");
        markOverdueFollowUps(facilityId);
        if(StringUtils.hasText(status)) oneOf(status,"OPEN","OVERDUE","COMPLETED","CANCELLED");
        List<Map<String,Object>> rows=jdbc.queryForList("""
          select f.id,f.patient_id,p.medical_record_number,p.given_name,p.family_name,
            f.encounter_id,f.due_at,f.task_type,f.instructions,f.status,f.assigned_to,
            f.completed_at,f.completion_note
           from follow_up_tasks f join patient_records p on p.tenant_id=f.tenant_id and p.id=f.patient_id
           join patient_facility_access pfa on pfa.tenant_id=f.tenant_id and pfa.facility_id=f.facility_id
             and pfa.patient_id=f.patient_id and pfa.access_status='ACTIVE'
          where f.tenant_id=? and f.facility_id=? and (? is null or f.status=?)
          order by f.due_at limit 500
          """,tenant(),facilityId,clean(status),clean(status));
        auditRead("outpatient.followups.read","follow_up_task",facilityId,rows.size());
        return rows;
    }

    @Transactional
    public int markOverdueFollowUps(UUID facilityId) {
        require(facilityId,"followup.manage");
        int changed=jdbc.update("""
          update follow_up_tasks set status='OVERDUE'
           where tenant_id=? and facility_id=? and status='OPEN' and due_at<now()
          """,tenant(),facilityId);
        if(changed>0) audit.record("followup.overdue_marked","follow_up_task_batch",facilityId.toString(),
            AuditEventService.Outcome.SUCCESS,null,null,facilityId,Map.of("count",changed));
        return changed;
    }

    @Transactional
    public Map<String,Object> operationalReport(UUID facilityId, OffsetDateTime from, OffsetDateTime to) {
        require(facilityId,"report.read");
        range(from,to);
        Map<String,Object> appointmentMetrics=jdbc.queryForMap("""
          select count(*) as total,count(*) filter(where status='NO_SHOW') as no_shows,
            count(*) filter(where status='CANCELLED') as cancelled,
            count(*) filter(where status in ('BOOKED','CONFIRMED')) as upcoming,
            round(100.0*count(*) filter(where status='NO_SHOW')/
              nullif(count(*) filter(where status<>'CANCELLED'),0),2) as no_show_rate_percent
           from appointments where tenant_id=? and facility_id=? and starts_at>=? and starts_at<?
          """,tenant(),facilityId,from,to);
        Map<String,Object> queueMetrics=jdbc.queryForMap("""
          select count(*) filter(where status='WAITING') as waiting,
            count(*) filter(where status='CALLED') as called,
            count(*) filter(where status='IN_SERVICE') as in_service,
            coalesce((select avg(extract(epoch from called_at-arrived_at)/60)
              from queue_tickets called
             where called.tenant_id=? and called.facility_id=? and called_at>=? and called_at<?),0) as average_wait_minutes
           from queue_tickets where tenant_id=? and facility_id=? and arrived_at>=? and arrived_at<?
          """,tenant(),facilityId,from,to,tenant(),facilityId,from,to);
        Map<String,Object> encounterMetrics=jdbc.queryForMap("""
          select count(*) as total,count(*) filter(where status='COMPLETED') as completed,
            count(*) filter(where status in ('OPEN','IN_PROGRESS')) as active
           from encounters where tenant_id=? and facility_id=? and started_at>=? and started_at<?
          """,tenant(),facilityId,from,to);
        Map<String,Object> triageMetrics=jdbc.queryForMap("""
          select count(*) as observations,
            count(*) filter(where escalation_reason is not null) as escalations,
            count(*) filter(where handoff_to is not null and handoff_acknowledged_at is null) as pending_handoffs
           from triage_observations where tenant_id=? and facility_id=? and observed_at>=? and observed_at<?
          """,tenant(),facilityId,from,to);
        Map<String,Object> orderMetrics=jdbc.queryForMap("""
          select count(*) as total,
            count(*) filter(where status='REQUESTED') as requested,
            count(*) filter(where status in ('AUTHORIZED','SCHEDULED')) as authorized,
            count(*) filter(where status='IN_PROGRESS') as in_progress,
            count(*) filter(where status='COMPLETED') as completed,
            count(*) filter(where status in ('CANCELLED','REJECTED')) as cancelled_or_rejected
           from clinical_orders where tenant_id=? and facility_id=? and ordered_at>=? and ordered_at<?
          """,tenant(),facilityId,from,to);
        Map<String,Object> finance=jdbc.queryForMap("""
          select coalesce(sum(total) filter(where status not in ('DRAFT','VOID')),0) as invoiced,
            coalesce(sum(amount_paid),0) as invoice_paid_balance,
            coalesce(sum(total-amount_paid) filter(where status in ('ISSUED','PARTIALLY_PAID')),0) as receivables,
            (select coalesce(sum(amount),0) from payments
              where tenant_id=? and facility_id=? and status in ('POSTED','REFUNDED')
                and received_at>=? and received_at<?) as cash_received,
            (select coalesce(sum(amount),0) from payment_refunds
              where tenant_id=? and facility_id=? and refunded_at>=? and refunded_at<?) as refunds
           from invoices where tenant_id=? and facility_id=? and created_at>=? and created_at<?
          """,tenant(),facilityId,from,to,tenant(),facilityId,from,to,tenant(),facilityId,from,to);
        finance.put("net_cash_received",((BigDecimal)finance.get("cash_received")).subtract((BigDecimal)finance.get("refunds")));
        Map<String,Object> result=Map.of("from",from,"to",to,"appointments",appointmentMetrics,"queue",queueMetrics,
            "triage",triageMetrics,"encounters",encounterMetrics,"orders",orderMetrics,"finance",finance);
        auditRead("outpatient.operational_report.read","outpatient_report",facilityId,1);
        return result;
    }

    private AppointmentInput resolveScheduleDefaults(UUID facilityId,AppointmentInput in) {
        if(in.scheduleId()==null) return in;
        Map<String,Object> schedule=jdbc.queryForMap("""
          select department_id,service_point_id,provider_user_id
            from provider_schedules where tenant_id=? and facility_id=? and id=? and is_active=true
          """,tenant(),facilityId,in.scheduleId());
        if(!Objects.equals(schedule.get("department_id"),in.departmentId()))
            throw new IllegalArgumentException("Selected schedule belongs to another department");
        UUID servicePoint=in.servicePointId()==null?(UUID)schedule.get("service_point_id"):in.servicePointId();
        UUID provider=in.providerUserId()==null?(UUID)schedule.get("provider_user_id"):in.providerUserId();
        return new AppointmentInput(in.patientId(),in.departmentId(),servicePoint,provider,in.scheduleId(),
            in.startsAt(),in.endsAt(),in.reason());
    }

    private void validateAppointment(UUID facilityId, AppointmentInput in) {
        requirePatientAccess(facilityId,in.patientId());
        activeDepartment(facilityId,in.departmentId());
        if(in.startsAt()==null||in.endsAt()==null||!in.endsAt().isAfter(in.startsAt())||
           Duration.between(in.startsAt(),in.endsAt()).toMinutes()>480)
            throw new IllegalArgumentException("Appointment time range is invalid");
        if(in.scheduleId()!=null) {
            Map<String,Object> schedule=jdbc.queryForMap("""
              select department_id,service_point_id,provider_user_id,weekday,starts_at,ends_at,
                slot_minutes,effective_from,effective_until,timezone,is_active
               from provider_schedules where tenant_id=? and facility_id=? and id=? for update
              """,tenant(),facilityId,in.scheduleId());
            if(!Boolean.TRUE.equals(schedule.get("is_active"))||
              !Objects.equals(schedule.get("department_id"),in.departmentId())||
              (schedule.get("service_point_id")!=null&&!Objects.equals(schedule.get("service_point_id"),in.servicePointId()))||
              (schedule.get("provider_user_id")!=null&&!Objects.equals(schedule.get("provider_user_id"),in.providerUserId())))
                throw new IllegalArgumentException("Appointment does not match the selected active schedule");
            ZoneId zone=ZoneId.of(String.valueOf(schedule.get("timezone")));
            LocalDateTime local=in.startsAt().atZoneSameInstant(zone).toLocalDateTime();
            LocalDate day=local.toLocalDate();
            int weekday=day.getDayOfWeek().getValue()%7;
            if(weekday!=((Number)schedule.get("weekday")).intValue()||
              day.isBefore(LocalDate.parse(String.valueOf(schedule.get("effective_from"))))||
              (schedule.get("effective_until")!=null&&day.isAfter(LocalDate.parse(String.valueOf(schedule.get("effective_until"))))))
                throw new IllegalArgumentException("Appointment is outside the schedule's effective day");
            LocalTime start=LocalTime.parse(String.valueOf(schedule.get("starts_at")));
            LocalTime end=LocalTime.parse(String.valueOf(schedule.get("ends_at")));
            LocalTime slotStart=local.toLocalTime();
            LocalDateTime localEnd=in.endsAt().atZoneSameInstant(zone).toLocalDateTime();
            int slotMinutes=((Number)schedule.get("slot_minutes")).intValue();
            long durationMinutes=Duration.between(local,localEnd).toMinutes();
            if(!localEnd.toLocalDate().equals(local.toLocalDate())||slotStart.isBefore(start)||localEnd.toLocalTime().isAfter(end)||durationMinutes<slotMinutes||
              (Duration.between(start,slotStart).toMinutes()%slotMinutes)!=0||durationMinutes%slotMinutes!=0)
                throw new IllegalArgumentException("Appointment is outside the schedule or not aligned to complete slots");
        }
        if(in.servicePointId()!=null) activeServicePoint(facilityId,in.departmentId(),in.servicePointId());
        if(in.providerUserId()!=null) {
            Boolean provider=jdbc.queryForObject("""
              select exists(select 1 from facility_memberships fm join tenant_memberships tm
                on tm.tenant_id=fm.tenant_id and tm.id=fm.membership_id
               where fm.tenant_id=? and fm.facility_id=? and tm.user_id=? and tm.membership_status='ACTIVE')
              """,Boolean.class,tenant(),facilityId,in.providerUserId());
            if(!Boolean.TRUE.equals(provider)) throw new IllegalArgumentException("Appointment provider must be an active facility member");
        }
    }

    private void enforcePrepaidGate(UUID facilityId, UUID orderId) {
        Map<String,Object> orderedService=jdbc.queryForMap("""
          select v.billing_policy from clinical_orders o
            join service_catalog_versions v on v.tenant_id=o.tenant_id and v.facility_id=o.facility_id
              and v.service_id=o.service_id and v.id=o.service_version_id
           where o.tenant_id=? and o.facility_id=? and o.id=?
          """,tenant(),facilityId,orderId);
        List<Map<String,Object>> rows=jdbc.queryForList("""
          select i.billing_policy,i.status,i.amount_paid,i.total,coalesce(p.require_payment_before_service,true) as require_payment
            from invoice_lines l join invoices i on i.tenant_id=l.tenant_id and i.id=l.invoice_id
            left join facility_billing_policies p on p.tenant_id=i.tenant_id and p.facility_id=i.facility_id
           where l.tenant_id=? and l.order_id=? order by i.created_at desc
          """,tenant(),orderId);
        boolean requirePayment=jdbc.queryForList("""
          select require_payment_before_service from facility_billing_policies where tenant_id=? and facility_id=?
          """,tenant(),facilityId).stream().findFirst().map(x->Boolean.TRUE.equals(x.get("require_payment_before_service"))).orElse(true);
        if(rows.isEmpty()) {
            String policy=String.valueOf(orderedService.get("billing_policy"));
            if(policy.equals("PREPAID")&&requirePayment) throw new IllegalStateException("Prepaid service requires an issued and fully paid invoice before service begins");
            return;
        }
        Map<String,Object> invoice=rows.get(0);
        if("PREPAID".equals(invoice.get("billing_policy"))&&requirePayment&&
          ((BigDecimal)invoice.get("amount_paid")).compareTo((BigDecimal)invoice.get("total"))<0)
            throw new IllegalStateException("Prepaid service cannot begin until its invoice is fully paid");
    }

    private UUID createQueueTicket(UUID facilityId, UUID appointmentId, UUID patientId,
                                   UUID servicePointId, UUID actor, String priority) {
        String ticket=nextNumber(facilityId,"QUEUE");
        return jdbc.queryForObject("""
          insert into queue_tickets(tenant_id,facility_id,appointment_id,patient_id,service_point_id,
            ticket_number,status,priority_code,created_by)
          values(?,?,?,?,?,?,'WAITING',?,?) returning id
          """,UUID.class,tenant(),facilityId,appointmentId,patientId,servicePointId,ticket,priority,actor);
    }

    private void updateAppointmentFromQueue(UUID facilityId, UUID appointmentId, String target) {
        Map<String,Object> a=lockRow("appointments",facilityId,appointmentId);
        String current=String.valueOf(a.get("status"));
        if(!appointmentTransitionAllowed(current,target)) throw new IllegalStateException("Appointment cannot follow queue transition");
        jdbc.update("update appointments set status=?,updated_at=now() where tenant_id=? and facility_id=? and id=?",
            target,tenant(),facilityId,appointmentId);
    }

    private Map<String,Object> lockRow(String table, UUID facilityId, UUID id) {
        if(!Set.of("appointments","queue_tickets","encounters","encounter_notes","clinical_orders","invoices","follow_up_tasks","payments").contains(table))
            throw new IllegalArgumentException("Unsupported resource");
        return jdbc.queryForMap("select * from "+table+" where tenant_id=? and facility_id=? and id=? for update",
            tenant(),facilityId,id);
    }

    private void requirePatientAccess(UUID facilityId, UUID patientId) {
        Boolean allowed=jdbc.queryForObject("""
          select exists(select 1 from patient_facility_access
            where tenant_id=? and facility_id=? and patient_id=? and access_status='ACTIVE')
          """,Boolean.class,tenant(),facilityId,patientId);
        if(!Boolean.TRUE.equals(allowed)) throw new IllegalArgumentException("Patient is not accessible at this facility");
    }

    private void activeDepartment(UUID facilityId,UUID departmentId) {
        Boolean active=jdbc.queryForObject("""
          select exists(select 1 from departments where tenant_id=? and facility_id=? and id=? and status='ACTIVE')
          """,Boolean.class,tenant(),facilityId,departmentId);
        if(!Boolean.TRUE.equals(active)) throw new IllegalArgumentException("Active department not found in this facility");
    }

    private void activeServicePoint(UUID facilityId, UUID departmentId, UUID servicePointId) {
        Boolean active=jdbc.queryForObject("""
          select exists(select 1 from service_points where tenant_id=? and facility_id=?
            and department_id=? and id=? and status='ACTIVE')
          """,Boolean.class,tenant(),facilityId,departmentId,servicePointId);
        if(!Boolean.TRUE.equals(active)) throw new IllegalArgumentException("Active service point not found in this department");
    }

    private String nextNumber(UUID facilityId,String key) {
        return jdbc.queryForObject("select medhub_next_number(?,?)",String.class,facilityId,key);
    }

    private UUID tenant() {
        UUID id=TenantContext.getTenantId();
        if(id==null) throw new IllegalStateException("Tenant context is required");
        return id;
    }

    private UUID actor() {
        Authentication authentication=SecurityContextHolder.getContext().getAuthentication();
        if(!(authentication instanceof JwtAuthenticationToken jwt)) throw new IllegalStateException("Authenticated OIDC identity is required");
        return jdbc.queryForObject("""
          select u.id from app_users u join tenant_memberships m on m.user_id=u.id
           where m.tenant_id=? and m.membership_status='ACTIVE' and u.status='ACTIVE'
             and u.identity_issuer=? and u.identity_subject=?
          """,UUID.class,tenant(),jwt.getToken().getIssuer().toString(),jwt.getToken().getSubject());
    }

    private void auditRead(String action,String resource,UUID facilityId,int resultCount) {
        audit.record(action,resource,facilityId.toString(),AuditEventService.Outcome.SUCCESS,
            null,null,facilityId,Map.of("result_count",resultCount));
    }

    private void require(UUID facilityId,String permission) {
        if(tenant()==null||!authorization.hasPermission(facilityId,permission))
            throw new org.springframework.security.access.AccessDeniedException("Permission denied");
    }

    private static void range(OffsetDateTime from,OffsetDateTime to) {
        if(from==null||to==null||!to.isAfter(from)||Duration.between(from,to).toDays()>93)
            throw new IllegalArgumentException("Report range must be valid and no longer than 93 days");
    }
    private static String oneOf(String value,String... allowed) {
        if(value==null) throw new IllegalArgumentException("A required state or code is missing");
        String normalized=value.trim().toUpperCase(Locale.ROOT);
        if(!Arrays.asList(allowed).contains(normalized)) throw new IllegalArgumentException("Unsupported state or code");
        return normalized;
    }
    private static String currency(String value) {
        if(value==null||!value.trim().matches("^[A-Za-z]{3}$")) throw new IllegalArgumentException("Currency must be a three-letter code");
        return value.trim().toUpperCase(Locale.ROOT);
    }
    private static String clean(String value) { return value==null||value.isBlank()?null:value.trim(); }
    private static boolean appointmentTransitionAllowed(String from,String to) {
        return switch(from) {
            case "BOOKED" -> Set.of("CONFIRMED","CHECKED_IN","CANCELLED","NO_SHOW").contains(to);
            case "CONFIRMED" -> Set.of("CHECKED_IN","CANCELLED","NO_SHOW").contains(to);
            case "CHECKED_IN" -> Set.of("IN_SERVICE","CANCELLED").contains(to);
            case "IN_SERVICE" -> Set.of("COMPLETED","CANCELLED").contains(to);
            default -> false;
        };
    }
    private static boolean queueTransitionAllowed(String from,String to) {
        return switch(from) {
            case "WAITING" -> Set.of("CALLED","CANCELLED","LEFT").contains(to);
            case "CALLED" -> Set.of("WAITING","IN_SERVICE","CANCELLED","LEFT").contains(to);
            case "IN_SERVICE" -> Set.of("COMPLETED","CANCELLED").contains(to);
            default -> false;
        };
    }
    private static boolean orderTransitionAllowed(String from,String to) {
        return switch(from) {
            case "REQUESTED" -> Set.of("AUTHORIZED","REJECTED","CANCELLED").contains(to);
            case "AUTHORIZED" -> Set.of("SCHEDULED","IN_PROGRESS","CANCELLED").contains(to);
            case "SCHEDULED" -> Set.of("IN_PROGRESS","CANCELLED").contains(to);
            case "IN_PROGRESS" -> Set.of("COMPLETED","CANCELLED").contains(to);
            default -> false;
        };
    }

    public record CatalogInput(UUID departmentId,String serviceCode,String displayName,String description,
      String category,BigDecimal defaultPrice,String currency,String billingPolicy,boolean requiresOrder,
      String changeReason) {}
    public record BillingPolicyInput(String defaultPolicy,boolean allowPostpaidOverride,
      boolean requirePaymentBeforeService,String currency) {}
    public record ScheduleInput(UUID departmentId,UUID servicePointId,UUID providerUserId,String resourceKey,
      int weekday,LocalTime startsAt,LocalTime endsAt,int slotMinutes,LocalDate effectiveFrom,
      LocalDate effectiveUntil,String timezone,String bookingPolicy,int maxConcurrent) {}
    public record AppointmentInput(UUID patientId,UUID departmentId,UUID servicePointId,UUID providerUserId,
      UUID scheduleId,OffsetDateTime startsAt,OffsetDateTime endsAt,String reason) {}
    public record WalkInInput(UUID patientId,UUID departmentId,UUID servicePointId,String reason) {}
    public record RescheduleInput(UUID departmentId,UUID servicePointId,UUID providerUserId,UUID scheduleId,
      OffsetDateTime startsAt,OffsetDateTime endsAt,String reason) {}
    public record AppointmentTransition(String status,String reason) {}
    public record QueueTransition(String status,String reason) {}
    public record TriageProtocolInput(String protocolCode,String protocolVersion,String displayName,
      List<String> acuityCodes,LocalDate effectiveFrom,LocalDate effectiveUntil,String changeReason) {}
    public record TriageProtocolRetirement(String reason) {}
    public record TriageInput(UUID patientId,UUID appointmentId,UUID queueTicketId,BigDecimal temperatureC,
      Integer systolicBp,Integer diastolicBp,Integer pulseBpm,Integer respiratoryRate,
      BigDecimal oxygenSaturation,BigDecimal weightKg,BigDecimal heightCm,Integer painScore,
      String acuityCode,String protocolCode,String protocolVersion,String escalationReason,UUID handoffTo,String notes) {}
    public record EncounterInput(UUID patientId,UUID appointmentId,UUID queueTicketId,String encounterType,UUID attendingUserId) {}
    public record EncounterTransition(String status,String reason) {}
    public record NoteInput(String noteType,String content,UUID amendsNoteId,String amendmentReason) {}
    public record DiagnosisInput(String codeSystem,String code,String displayText,String diagnosisType) {}
    public record OrderInput(UUID serviceId,String priorityCode,String clinicalIndication) {}
    public record OrderTransition(String status,String reason) {}
    public record InvoiceLineInput(UUID serviceId,UUID orderId,BigDecimal quantity,BigDecimal unitPrice,String priceOverrideReason) {}
    public record InvoiceInput(UUID patientId,UUID encounterId,String billingPolicy,List<InvoiceLineInput> lines) {}
    public record PaymentInput(BigDecimal amount,String currency,String method,String externalReference,String idempotencyKey) {}
    public record PaymentReversal(String status,String reason) {}
    public record RefundInput(BigDecimal amount,String currency,String reason,String externalReference,String idempotencyKey) {}
    public record RefundResult(UUID refundId,String refundNumber,String receiptNumber,boolean replayed) {}
    public record FollowUpInput(UUID patientId,UUID encounterId,OffsetDateTime dueAt,String taskType,
      String instructions,UUID assignedTo) {}
    public record FollowUpTransition(String status,String note) {}
    public record CheckInResult(UUID appointmentId,UUID queueTicketId,String appointmentNumber) {}
    public record PaymentResult(UUID paymentId,String paymentNumber,String receiptNumber,boolean replayed) {}
}