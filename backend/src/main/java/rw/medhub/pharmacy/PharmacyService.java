package rw.medhub.pharmacy;

import java.util.*;
import java.math.BigDecimal;
import rw.medhub.platform.audit.AuditEventService;
import rw.medhub.platform.security.MedHubAuthorization;
import rw.medhub.platform.tenant.TenantContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

@Service
public class PharmacyService {
    private final JdbcTemplate db;
    private final MedHubAuthorization auth;
    private final AuditEventService audit;
    public PharmacyService(JdbcTemplate db, MedHubAuthorization auth, AuditEventService audit) {
        this.db=db; this.auth=auth; this.audit=audit;
    }
    private UUID scope(UUID f,String permission) {
        UUID t=TenantContext.getTenantId();
        if(t==null || !auth.hasPermission(f,permission)) throw new AccessDeniedException("Permission denied");
        return t;
    }
    private UUID scopeAny(UUID f,String... permissions) {
        UUID t=TenantContext.getTenantId();
        if(t==null || Arrays.stream(permissions).noneMatch(p->auth.hasPermission(f,p)))
            throw new AccessDeniedException("Permission denied");
        return t;
    }
    private UUID actor(UUID t) {
        var a=SecurityContextHolder.getContext().getAuthentication();
        if(!(a instanceof JwtAuthenticationToken jwt) || jwt.getToken().getIssuer()==null)
            throw new AccessDeniedException("Authenticated identity required");
        return db.queryForObject("""
            select u.id from app_users u join tenant_memberships m on m.user_id=u.id
            where m.tenant_id=? and m.membership_status='ACTIVE' and u.status='ACTIVE'
              and u.identity_issuer=? and u.identity_subject=?
            """,UUID.class,t,jwt.getToken().getIssuer().toString(),jwt.getToken().getSubject());
    }
    private String required(String s) {
        if(!StringUtils.hasText(s)) throw new IllegalArgumentException("Required value missing");
        return s.trim();
    }
    private BigDecimal positive(BigDecimal q) {
        if(q==null || q.signum()<=0 || q.scale()>3 || q.compareTo(new BigDecimal("999999999.999"))>0)
            throw new IllegalArgumentException("Invalid quantity");
        return q;
    }
    private void event(UUID f,UUID id,String action) {
        audit.record("pharmacy."+action,"pharmacy",id.toString(),AuditEventService.Outcome.SUCCESS,
            "PHARMACY_WORKFLOW",null,f,Map.of());
    }
    @Transactional
    public UUID medication(UUID f,String code,String name,String strength,String unit) {
        UUID t=scope(f,"pharmacy.catalog"),u=actor(t);
        UUID id=db.queryForObject("""
            insert into pharmacy_medications(tenant_id,facility_id,code,name,strength,unit,created_by)
            values(?,?,?,?,?,?,?) returning id
            """,UUID.class,t,f,required(code),required(name),required(strength),required(unit),u);
        event(f,id,"catalog.created"); return id;
    }
    @Transactional(readOnly=true)
    public List<Map<String,Object>> catalog(UUID f) {
        UUID t=scope(f,"pharmacy.read");
        return db.queryForList("select id,code,name,strength,unit,active from pharmacy_medications where tenant_id=? and facility_id=? order by name",t,f);
    }
    @Transactional
    public UUID lot(UUID f,UUID medication,String number,java.time.LocalDate expiry) {
        UUID t=scope(f,"pharmacy.catalog"); actor(t);
        if(expiry==null) throw new IllegalArgumentException("Expiry required");
        UUID id=db.queryForObject("""
            insert into pharmacy_lots(tenant_id,facility_id,medication_id,lot_number,expiry_date)
            select tenant_id,facility_id,id,?,? from pharmacy_medications
            where tenant_id=? and facility_id=? and id=? and active returning id
            """,UUID.class,required(number),expiry,t,f,medication);
        event(f,id,"lot.created"); return id;
    }
    @Transactional
    public UUID prescribe(UUID f,UUID encounter,UUID patient,UUID medication,BigDecimal quantity,
                          String doseInstruction,String routeCode,String frequencyInstruction,
                          String durationInstruction,String instructions) {
        return prescribe(f,encounter,patient,medication,quantity,doseInstruction,routeCode,
            frequencyInstruction,durationInstruction,instructions,null,null,null,null);
    }

    @Transactional
    public UUID prescribe(UUID f,UUID encounter,UUID patient,UUID medication,BigDecimal quantity,
                          String doseInstruction,String routeCode,String frequencyInstruction,
                          String durationInstruction,String instructions,BigDecimal doseAmount,
                          String doseUnit,BigDecimal frequencyPerDay,Integer durationDays) {
        UUID t=scope(f,"pharmacy.prescribe"),u=actor(t);
        String dose=required(doseInstruction),route=required(routeCode).toUpperCase(Locale.ROOT),
            frequency=required(frequencyInstruction),duration=required(durationInstruction);
        UUID id=db.queryForObject("""
            insert into pharmacy_prescriptions(tenant_id,facility_id,patient_id,encounter_id,medication_id,
              quantity,instructions,dose_instruction,route_code,frequency_instruction,duration_instruction,
              dose_amount,dose_unit,frequency_per_day,duration_days,prescribed_by,signed_by,signed_at)
            select e.tenant_id,e.facility_id,e.patient_id,e.id,m.id,?,?,?,?,?,?,?,?,?,?,?, ?,now()
            from encounters e join pharmacy_medications m on m.tenant_id=e.tenant_id and m.facility_id=e.facility_id and m.id=? and m.active
            join patient_facility_access a on a.tenant_id=e.tenant_id and a.facility_id=e.facility_id and a.patient_id=e.patient_id and a.access_status='ACTIVE'
            join patient_records p on p.tenant_id=e.tenant_id and p.id=e.patient_id and p.record_status='ACTIVE'
            where e.tenant_id=? and e.facility_id=? and e.id=? and e.patient_id=? and e.status='IN_PROGRESS'
            returning id
            """,UUID.class,positive(quantity),required(instructions),dose,route,frequency,duration,
            doseAmount,doseUnit,frequencyPerDay,durationDays,u,u,medication,t,f,encounter,patient);
        validatePrescriptionSafety(t,f,patient,medication,doseAmount,doseUnit,frequencyPerDay,durationDays);
        event(f,id,"prescribed"); return id;
    }

    private void validatePrescriptionSafety(UUID tenant,UUID facility,UUID patient,UUID medication,
        BigDecimal doseAmount,String doseUnit,BigDecimal frequencyPerDay,Integer durationDays) {
        boolean anyStructured=doseAmount!=null || StringUtils.hasText(doseUnit)
            || frequencyPerDay!=null || durationDays!=null;
        boolean allStructured=doseAmount!=null && StringUtils.hasText(doseUnit)
            && frequencyPerDay!=null && durationDays!=null;
        if(anyStructured && !allStructured)
            throw new IllegalArgumentException("Structured dose, unit, daily frequency and duration must be supplied together");
        if(allStructured && (doseAmount.signum()<=0 || frequencyPerDay.signum()<=0 || durationDays<1))
            throw new IllegalArgumentException("Structured dose, frequency and duration must be positive");

        List<Map<String,Object>> formulary=db.queryForList("""
            select decision from pharmacy_formulary_rules
            where tenant_id=? and facility_id=? and medication_id=? and status='APPROVED'
            """,tenant,facility,medication);
        if(!formulary.isEmpty() && !"APPROVED".equals(formulary.get(0).get("decision")))
            throw new IllegalArgumentException("Medication is restricted or excluded by the approved facility formulary");

        Integer allergyCount=db.queryForObject("""
            select count(*) from patient_medication_allergies
            where tenant_id=? and facility_id=? and patient_id=? and medication_id=? and status='ACTIVE'
            """,Integer.class,tenant,facility,patient,medication);
        if(allergyCount!=null && allergyCount>0)
            throw new IllegalArgumentException("Prescription blocked by an active recorded medication allergy");

        Integer interactionCount=db.queryForObject("""
            select count(*) from pharmacy_interaction_rules rule
            join pharmacy_prescriptions existing on existing.tenant_id=rule.tenant_id
              and existing.facility_id=rule.facility_id and existing.patient_id=?
              and existing.medication_id=case when rule.medication_a_id=? then rule.medication_b_id else rule.medication_a_id end
              and existing.status in ('PENDING','APPROVED','PARTIALLY_DISPENSED')
            where rule.tenant_id=? and rule.facility_id=? and rule.status='APPROVED'
              and rule.action in ('BLOCK','REQUIRE_REVIEW')
              and ((rule.medication_a_id=? and rule.medication_b_id=existing.medication_id)
                or (rule.medication_b_id=? and rule.medication_a_id=existing.medication_id))
            """,Integer.class,patient,medication,tenant,facility,medication,medication);
        if(interactionCount!=null && interactionCount>0)
            throw new IllegalArgumentException("Prescription blocked by an approved medication interaction rule");

        List<Map<String,Object>> limits=db.queryForList("""
            select dose_unit,max_single_dose,max_daily_dose from pharmacy_dose_limits
            where tenant_id=? and facility_id=? and medication_id=? and status='APPROVED'
            """,tenant,facility,medication);
        if(!limits.isEmpty()) {
            if(!allStructured)
                throw new IllegalArgumentException("This medication requires structured dose, unit, frequency and duration");
            Map<String,Object> limit=limits.get(0);
            if(!Objects.equals(limit.get("dose_unit"),doseUnit))
                throw new IllegalArgumentException("Structured dose unit must match the approved dose-limit unit");
            BigDecimal maxSingle=(BigDecimal)limit.get("max_single_dose");
            BigDecimal maxDaily=(BigDecimal)limit.get("max_daily_dose");
            if(doseAmount.compareTo(maxSingle)>0 || doseAmount.multiply(frequencyPerDay).compareTo(maxDaily)>0)
                throw new IllegalArgumentException("Prescription exceeds the approved single-dose or daily-dose limit");
        }
    }

    @Transactional(readOnly=true)
    public List<Map<String,Object>> formularyRules(UUID f) {
        UUID t=scope(f,"pharmacy.read");
        return db.queryForList("""
            select r.id,r.medication_id,m.name,m.strength,r.decision,r.clinical_note,r.status,
              r.created_by,r.approved_by,r.approved_at,r.approval_note
            from pharmacy_formulary_rules r join pharmacy_medications m
              on m.tenant_id=r.tenant_id and m.facility_id=r.facility_id and m.id=r.medication_id
            where r.tenant_id=? and r.facility_id=? order by m.name,r.created_at desc
            """,t,f);
    }

    @Transactional(readOnly=true)
    public List<Map<String,Object>> interactionRules(UUID f) {
        UUID t=scope(f,"pharmacy.read");
        return db.queryForList("""
            select r.id,r.medication_a_id,a.name as medication_a,r.medication_b_id,b.name as medication_b,
              r.severity,r.action,r.clinical_note,r.status,r.approved_by,r.approved_at
            from pharmacy_interaction_rules r
            join pharmacy_medications a on a.tenant_id=r.tenant_id and a.facility_id=r.facility_id and a.id=r.medication_a_id
            join pharmacy_medications b on b.tenant_id=r.tenant_id and b.facility_id=r.facility_id and b.id=r.medication_b_id
            where r.tenant_id=? and r.facility_id=? order by a.name,b.name
            """,t,f);
    }

    @Transactional(readOnly=true)
    public List<Map<String,Object>> doseLimits(UUID f) {
        UUID t=scope(f,"pharmacy.read");
        return db.queryForList("""
            select r.id,r.medication_id,m.name,m.strength,r.dose_unit,r.max_single_dose,
              r.max_daily_dose,r.clinical_note,r.status,r.approved_by,r.approved_at
            from pharmacy_dose_limits r join pharmacy_medications m
              on m.tenant_id=r.tenant_id and m.facility_id=r.facility_id and m.id=r.medication_id
            where r.tenant_id=? and r.facility_id=? order by m.name
            """,t,f);
    }

    @Transactional(readOnly=true)
    public List<Map<String,Object>> patientAllergies(UUID f,UUID patientId) {
        UUID t=scope(f,"pharmacy.read");
        return db.queryForList("""
            select a.id,a.medication_id,m.name,m.strength,a.allergen_code,a.allergen_label,
              a.reaction,a.severity,a.status,a.recorded_by,a.recorded_at,a.resolved_by,a.resolved_at,a.resolution_note
            from patient_medication_allergies a join pharmacy_medications m
              on m.tenant_id=a.tenant_id and m.facility_id=a.facility_id and m.id=a.medication_id
            join patient_facility_access p on p.tenant_id=a.tenant_id and p.facility_id=a.facility_id
              and p.patient_id=a.patient_id and p.access_status='ACTIVE'
            where a.tenant_id=? and a.facility_id=? and a.patient_id=?
            order by a.recorded_at desc
            """,t,f,patientId);
    }

    @Transactional
    public UUID recordMedicationAllergy(UUID f,UUID patientId,UUID medicationId,String allergenCode,
        String allergenLabel,String reaction,String severity) {
        UUID t=scope(f,"pharmacy.safety.manage"),user=actor(t);
        Integer access=db.queryForObject("""
            select count(*) from patient_facility_access a join patient_records p
              on p.tenant_id=a.tenant_id and p.facility_id=a.facility_id and p.id=a.patient_id
            where a.tenant_id=? and a.facility_id=? and a.patient_id=?
              and a.access_status='ACTIVE' and p.record_status='ACTIVE'
            """,Integer.class,t,f,patientId);
        if(access==null || access!=1) throw new AccessDeniedException("Active patient facility access is required");
        String level=required(severity).toUpperCase(Locale.ROOT);
        if(!Set.of("MILD","MODERATE","SEVERE","LIFE_THREATENING","UNKNOWN").contains(level))
            throw new IllegalArgumentException("Unsupported allergy severity");
        UUID id=db.queryForObject("""
            insert into patient_medication_allergies(tenant_id,facility_id,patient_id,medication_id,
              allergen_code,allergen_label,reaction,severity,recorded_by)
            values(?,?,?,?,?,?,?,?,?) returning id
            """,UUID.class,t,f,patientId,medicationId,required(allergenCode),required(allergenLabel),
            required(reaction),level,user);
        event(f,id,"allergy.recorded"); return id;
    }

    @Transactional
    public void resolveMedicationAllergy(UUID f,UUID allergyId,String note) {
        UUID t=scope(f,"pharmacy.safety.manage"),user=actor(t);
        Map<String,Object> row=db.queryForMap("""
            select status from patient_medication_allergies
            where tenant_id=? and facility_id=? and id=? for update
            """,t,f,allergyId);
        if(!"ACTIVE".equals(row.get("status"))) throw new IllegalArgumentException("Only an active allergy record can be resolved");
        db.update("""
            update patient_medication_allergies set status='RESOLVED',resolved_by=?,resolved_at=now(),resolution_note=?
            where tenant_id=? and facility_id=? and id=?
            """,user,required(note),t,f,allergyId);
        event(f,allergyId,"allergy.resolved");
    }

    @Transactional
    public UUID createFormularyRule(UUID f,UUID medicationId,String decision,String clinicalNote) {
        UUID t=scope(f,"pharmacy.safety.manage"),user=actor(t);
        String choice=required(decision).toUpperCase(Locale.ROOT);
        if(!Set.of("APPROVED","RESTRICTED","EXCLUDED").contains(choice))
            throw new IllegalArgumentException("Unsupported formulary decision");
        return db.queryForObject("""
            insert into pharmacy_formulary_rules(tenant_id,facility_id,medication_id,decision,clinical_note,created_by)
            values(?,?,?,?,?,?) returning id
            """,UUID.class,t,f,medicationId,choice,required(clinicalNote),user);
    }

    @Transactional
    public UUID createInteractionRule(UUID f,UUID medicationA,UUID medicationB,String severity,
        String action,String clinicalNote) {
        UUID t=scope(f,"pharmacy.safety.manage"),user=actor(t);
        if(medicationA==null || medicationB==null || medicationA.equals(medicationB))
            throw new IllegalArgumentException("Two different medications are required for an interaction rule");
        String level=required(severity).toUpperCase(Locale.ROOT);
        String decision=required(action).toUpperCase(Locale.ROOT);
        if(!Set.of("MODERATE","MAJOR","CONTRAINDICATED").contains(level)
            || !Set.of("BLOCK","REQUIRE_REVIEW").contains(decision))
            throw new IllegalArgumentException("Unsupported interaction severity or action");
        return db.queryForObject("""
            insert into pharmacy_interaction_rules(tenant_id,facility_id,medication_a_id,medication_b_id,
              severity,action,clinical_note,created_by)
            values(?,?,least(?::uuid,?::uuid),greatest(?::uuid,?::uuid),?,?,?,?) returning id
            """,UUID.class,t,f,medicationA,medicationB,medicationA,medicationB,level,decision,required(clinicalNote),user);
    }

    @Transactional
    public UUID createDoseLimit(UUID f,UUID medicationId,String unit,BigDecimal maxSingleDose,
        BigDecimal maxDailyDose,String clinicalNote) {
        UUID t=scope(f,"pharmacy.safety.manage"),user=actor(t);
        if(maxSingleDose==null || maxDailyDose==null || maxSingleDose.signum()<=0
            || maxDailyDose.compareTo(maxSingleDose)<0)
            throw new IllegalArgumentException("Dose limits must be positive and daily maximum cannot be below single-dose maximum");
        return db.queryForObject("""
            insert into pharmacy_dose_limits(tenant_id,facility_id,medication_id,dose_unit,
              max_single_dose,max_daily_dose,clinical_note,created_by)
            values(?,?,?,?,?,?,?,?) returning id
            """,UUID.class,t,f,medicationId,required(unit),maxSingleDose,maxDailyDose,required(clinicalNote),user);
    }

    @Transactional
    public void approveFormularyRule(UUID f,UUID id,String note) {
        approveSafetyRule(f,id,note,"pharmacy_formulary_rules","formulary.approved");
    }
    @Transactional
    public void approveInteractionRule(UUID f,UUID id,String note) {
        approveSafetyRule(f,id,note,"pharmacy_interaction_rules","interaction.approved");
    }
    @Transactional
    public void approveDoseLimit(UUID f,UUID id,String note) {
        approveSafetyRule(f,id,note,"pharmacy_dose_limits","dose_limit.approved");
    }

    private void approveSafetyRule(UUID f,UUID id,String note,String table,String action) {
        UUID t=scope(f,"pharmacy.safety.manage"),user=actor(t);
        Map<String,Object> row=db.queryForMap("select status,created_by from "+table+
            " where tenant_id=? and facility_id=? and id=? for update",t,f,id);
        if(!"DRAFT".equals(row.get("status"))) throw new IllegalArgumentException("Only a draft pharmacy safety rule can be approved");
        if(user.equals(row.get("created_by"))) throw new AccessDeniedException("Independent pharmacy clinical approval required");
        db.update("update "+table+" set status='APPROVED',approved_by=?,approved_at=now(),approval_note=? "+
            "where tenant_id=? and facility_id=? and id=?",user,required(note),t,f,id);
        event(f,id,action);
    }

    private Map<String,Object> lockPrescription(UUID t,UUID f,UUID id) {
        return db.queryForMap("""
            select r.* from pharmacy_prescriptions r
            join patient_facility_access a on a.tenant_id=r.tenant_id and a.facility_id=r.facility_id
             and a.patient_id=r.patient_id and a.access_status='ACTIVE'
            join patient_records p on p.tenant_id=r.tenant_id and p.id=r.patient_id and p.record_status='ACTIVE'
            where r.tenant_id=? and r.facility_id=? and r.id=? for update of r
            """,t,f,id);
    }
    @Transactional(readOnly=true)
    public List<Map<String,Object>> worklist(UUID f) {
        UUID t=scope(f,"pharmacy.read");
        return db.queryForList("""
            select r.*,m.name,m.strength,m.unit from pharmacy_prescriptions r
            join pharmacy_medications m on m.tenant_id=r.tenant_id and m.facility_id=r.facility_id and m.id=r.medication_id
            join patient_facility_access a on a.tenant_id=r.tenant_id and a.facility_id=r.facility_id
             and a.patient_id=r.patient_id and a.access_status='ACTIVE'
            join patient_records p on p.tenant_id=r.tenant_id and p.id=r.patient_id and p.record_status='ACTIVE'
            where r.tenant_id=? and r.facility_id=? order by r.prescribed_at,r.id
            """,t,f);
    }
    @Transactional(readOnly=true)
    public List<Map<String,Object>> medicationHistory(UUID f,UUID patientId) {
        UUID t=scope(f,"pharmacy.read");
        Integer access=db.queryForObject("""
            select count(*) from patient_facility_access a
            join patient_records p on p.tenant_id=a.tenant_id and p.id=a.patient_id
            where a.tenant_id=? and a.facility_id=? and a.patient_id=?
              and a.access_status='ACTIVE' and p.record_status='ACTIVE'
            """,Integer.class,t,f,patientId);
        if(access==null || access!=1) throw new AccessDeniedException("Active patient facility access is required");
        return db.queryForList("""
            select r.id,r.status,r.quantity,r.dispensed_quantity,r.dose_instruction,r.route_code,
              r.frequency_instruction,r.duration_instruction,r.instructions,r.prescribed_at,r.prescribed_by,
              r.signed_by,r.signed_at,r.reviewed_by,r.reviewed_at,r.review_note,r.cancelled_at,
              r.cancellation_reason,m.code,m.name,m.strength,m.unit,
              coalesce(d.dispensed_medications,m.name) as dispensed_medications,
              coalesce(d.dispense_count,0) as dispense_count,
              coalesce(d.dispensed_quantity,0) as ledger_dispensed_quantity,
              coalesce(d.administered_quantity,0) as administered_quantity,
              coalesce(d.returned_quantity,0) as returned_quantity
            from pharmacy_prescriptions r
            join pharmacy_medications m on m.tenant_id=r.tenant_id and m.facility_id=r.facility_id and m.id=r.medication_id
            join patient_facility_access a on a.tenant_id=r.tenant_id and a.facility_id=r.facility_id
              and a.patient_id=r.patient_id and a.access_status='ACTIVE'
            join patient_records p on p.tenant_id=r.tenant_id and p.id=r.patient_id and p.record_status='ACTIVE'
            left join lateral (
              select count(*) as dispense_count,coalesce(sum(pm.quantity),0) as dispensed_quantity,
                coalesce((select sum(a.administered_quantity) from pharmacy_administration_events a
                  where a.tenant_id=r.tenant_id and a.facility_id=r.facility_id
                    and a.prescription_id=r.id and a.outcome='ADMINISTERED'),0) as administered_quantity,
                coalesce((select sum(dr.quantity) from pharmacy_dispense_returns dr
                  join pharmacy_movements original on original.tenant_id=dr.tenant_id
                    and original.facility_id=dr.facility_id and original.id=dr.original_movement_id
                  where original.tenant_id=r.tenant_id and original.facility_id=r.facility_id
                    and original.prescription_id=r.id),0) as returned_quantity,
              string_agg(distinct dm.name||' '||dm.strength,', ') as dispensed_medications
              from pharmacy_movements pm
              join pharmacy_lots pl on pl.tenant_id=pm.tenant_id and pl.facility_id=pm.facility_id and pl.id=pm.lot_id
              join pharmacy_medications dm on dm.tenant_id=pl.tenant_id and dm.facility_id=pl.facility_id and dm.id=pl.medication_id
              where pm.tenant_id=r.tenant_id and pm.facility_id=r.facility_id
                and pm.prescription_id=r.id and pm.kind='DISPENSE'
            ) d on true
            where r.tenant_id=? and r.facility_id=? and r.patient_id=?
            order by r.prescribed_at desc,r.id
            """,t,f,patientId);
    }

    @Transactional(readOnly=true)
    public List<Map<String,Object>> administrationWorklist(UUID f) {
        UUID t=scope(f,"pharmacy.read");
        return db.queryForList("""
            select d.id as dispense_movement_id,d.quantity as dispensed_quantity,
              p.id as prescription_id,p.patient_id,p.status as prescription_status,
              p.dose_instruction,p.route_code,p.frequency_instruction,p.duration_instruction,
              p.instructions,m.name,m.strength,m.unit,l.lot_number,l.expiry_date,
              coalesce(a.administered_quantity,0) as administered_quantity,
              coalesce(r.returned_quantity,0) as returned_quantity,
              d.quantity-coalesce(a.administered_quantity,0)-coalesce(r.returned_quantity,0) as available_quantity
            from pharmacy_movements d
            join pharmacy_prescriptions p on p.tenant_id=d.tenant_id and p.facility_id=d.facility_id and p.id=d.prescription_id
            join pharmacy_lots l on l.tenant_id=d.tenant_id and l.facility_id=d.facility_id and l.id=d.lot_id
            join pharmacy_medications m on m.tenant_id=l.tenant_id and m.facility_id=l.facility_id and m.id=l.medication_id
            join patient_facility_access x on x.tenant_id=p.tenant_id and x.facility_id=p.facility_id
              and x.patient_id=p.patient_id and x.access_status='ACTIVE'
            join patient_records pr on pr.tenant_id=p.tenant_id and pr.id=p.patient_id and pr.record_status='ACTIVE'
            left join lateral (select coalesce(sum(administered_quantity),0) as administered_quantity
              from pharmacy_administration_events a where a.tenant_id=d.tenant_id and a.facility_id=d.facility_id
                and a.dispense_movement_id=d.id and a.outcome='ADMINISTERED') a on true
            left join lateral (select coalesce(sum(quantity),0) as returned_quantity
              from pharmacy_dispense_returns r where r.tenant_id=d.tenant_id and r.facility_id=d.facility_id
                and r.original_movement_id=d.id) r on true
            where d.tenant_id=? and d.facility_id=? and d.kind='DISPENSE'
              and d.quantity>coalesce(a.administered_quantity,0)+coalesce(r.returned_quantity,0)
            order by p.patient_id,p.prescribed_at,d.created_at,d.id
            """,t,f);
    }

    @Transactional(readOnly=true)
    public List<Map<String,Object>> administrationHistory(UUID f,UUID patientId) {
        UUID t=scope(f,"pharmacy.read");
        Integer access=db.queryForObject("""
            select count(*) from patient_facility_access a
            join patient_records p on p.tenant_id=a.tenant_id and p.id=a.patient_id
            where a.tenant_id=? and a.facility_id=? and a.patient_id=?
              and a.access_status='ACTIVE' and p.record_status='ACTIVE'
            """,Integer.class,t,f,patientId);
        if(access==null || access!=1) throw new AccessDeniedException("Active patient facility access is required");
        return db.queryForList("""
            select a.id,a.outcome,a.administered_quantity,a.route_code,a.reason,a.administered_at,a.administered_by,
              p.id as prescription_id,p.dose_instruction,p.frequency_instruction,p.duration_instruction,
              m.name,m.strength,m.unit,d.id as dispense_movement_id
            from pharmacy_administration_events a
            join pharmacy_prescriptions p on p.tenant_id=a.tenant_id and p.facility_id=a.facility_id and p.id=a.prescription_id
            join pharmacy_medications m on m.tenant_id=p.tenant_id and m.facility_id=p.facility_id and m.id=p.medication_id
            join pharmacy_movements d on d.tenant_id=a.tenant_id and d.facility_id=a.facility_id and d.id=a.dispense_movement_id
            join patient_facility_access x on x.tenant_id=a.tenant_id and x.facility_id=a.facility_id
              and x.patient_id=a.patient_id and x.access_status='ACTIVE'
            join patient_records pr on pr.tenant_id=a.tenant_id and pr.id=a.patient_id and pr.record_status='ACTIVE'
            where a.tenant_id=? and a.facility_id=? and a.patient_id=?
            order by a.administered_at desc,a.id
            """,t,f,patientId);
    }

    @Transactional
    public UUID recordAdministration(UUID f,UUID dispenseMovementId,AdministrationInput input) {
        UUID t=scope(f,"medication.administer"),u=actor(t);
        String key=required(input.idempotencyKey());
        db.query("select pg_advisory_xact_lock(hashtextextended(?,0))",rs->null,t+":"+f+":"+key);
        List<Map<String,Object>> prior=db.queryForList("""
            select id,dispense_movement_id,outcome,administered_quantity,route_code,reason
            from pharmacy_administration_events where tenant_id=? and facility_id=? and idempotency_key=?
            """,t,f,key);
        String outcome=required(input.outcome()).toUpperCase(Locale.ROOT);
        if(!Set.of("ADMINISTERED","NOT_GIVEN","HELD").contains(outcome))
            throw new IllegalArgumentException("Invalid medication administration outcome");
        BigDecimal quantity="ADMINISTERED".equals(outcome)?positive(input.quantity()):BigDecimal.ZERO;
        String route="ADMINISTERED".equals(outcome)?required(input.routeCode()).toUpperCase(Locale.ROOT):null;
        String reason=StringUtils.hasText(input.reason())?input.reason().trim():null;
        if(!"ADMINISTERED".equals(outcome) && !StringUtils.hasText(reason))
            throw new IllegalArgumentException("A reason is required when a medication is not given or is held");
        if(!"ADMINISTERED".equals(outcome) && input.quantity()!=null && input.quantity().signum()!=0)
            throw new IllegalArgumentException("Not-given and held events must have zero administered quantity");

        if(!prior.isEmpty()) {
            Map<String,Object> old=prior.get(0);
            if(!dispenseMovementId.equals(old.get("dispense_movement_id")) || !outcome.equals(old.get("outcome"))
                || quantity.compareTo((BigDecimal)old.get("administered_quantity"))!=0
                || !Objects.equals(route,old.get("route_code")) || !Objects.equals(reason,old.get("reason")))
                throw new IllegalArgumentException("Administration idempotency key conflict");
            return (UUID)old.get("id");
        }

        Map<String,Object> original=db.queryForMap("""
            select lot_id,kind,prescription_id,quantity from pharmacy_movements
            where tenant_id=? and facility_id=? and id=?
            """,t,f,dispenseMovementId);
        if(!"DISPENSE".equals(original.get("kind")) || original.get("prescription_id")==null)
            throw new IllegalArgumentException("A posted dispense movement is required");
        UUID lot=(UUID)original.get("lot_id"),prescription=(UUID)original.get("prescription_id");
        Map<String,Object> lotRow=lockLot(t,f,lot);
        db.queryForMap("select id from pharmacy_movements where tenant_id=? and facility_id=? and id=? for update",t,f,dispenseMovementId);
        Map<String,Object> p=lockPrescription(t,f,prescription);
        if(!Set.of("PARTIALLY_DISPENSED","DISPENSED").contains(p.get("status")))
            throw new IllegalArgumentException("Only a partially or fully dispensed prescription can be administered");
        if("ADMINISTERED".equals(outcome)) {
            if(Boolean.TRUE.equals(lotRow.get("expired")))
                throw new IllegalArgumentException("Expired medication cannot be administered");
            if(!route.equals(String.valueOf(p.get("route_code"))))
                throw new IllegalArgumentException("Administration route must match the signed prescription");
        }
        BigDecimal alreadyAdministered=db.queryForObject("""
            select coalesce(sum(administered_quantity),0) from pharmacy_administration_events
            where tenant_id=? and facility_id=? and dispense_movement_id=? and outcome='ADMINISTERED'
            """,BigDecimal.class,t,f,dispenseMovementId);
        BigDecimal alreadyReturned=db.queryForObject("""
            select coalesce(sum(quantity),0) from pharmacy_dispense_returns
            where tenant_id=? and facility_id=? and original_movement_id=?
            """,BigDecimal.class,t,f,dispenseMovementId);
        if(alreadyAdministered.add(alreadyReturned).add(quantity).compareTo((BigDecimal)original.get("quantity"))>0)
            throw new IllegalArgumentException("Administration exceeds the unreturned dispensed quantity");
        UUID id=db.queryForObject("""
            insert into pharmacy_administration_events(tenant_id,facility_id,patient_id,prescription_id,
              dispense_movement_id,outcome,administered_quantity,route_code,reason,administered_by,idempotency_key)
            values(?,?,?,?,?,?,?,?,?,?,?) returning id
            """,UUID.class,t,f,p.get("patient_id"),prescription,dispenseMovementId,outcome,quantity,route,reason,u,key);
        event(f,id,"medication."+outcome.toLowerCase(Locale.ROOT));
        return id;
    }

    @Transactional
    public UUID requestSubstitution(UUID f,UUID prescriptionId,UUID substituteMedicationId,String reason,String idempotencyKey) {
        UUID t=scope(f,"pharmacy.substitute.request"),u=actor(t);
        String note=required(reason),key=required(idempotencyKey);
        db.query("select pg_advisory_xact_lock(hashtextextended(?,0))",rs->null,t+":"+f+":"+key);
        List<Map<String,Object>> prior=db.queryForList("""
            select id,prescription_id,substitute_medication_id,reason from pharmacy_substitution_requests
            where tenant_id=? and facility_id=? and idempotency_key=?
            """,t,f,key);
        if(!prior.isEmpty()) {
            Map<String,Object> old=prior.get(0);
            if(prescriptionId.equals(old.get("prescription_id"))
                && substituteMedicationId.equals(old.get("substitute_medication_id"))
                && note.equals(old.get("reason"))) return (UUID)old.get("id");
            throw new IllegalArgumentException("Substitution idempotency key conflict");
        }
        Map<String,Object> prescription=lockPrescription(t,f,prescriptionId);
        if(!"APPROVED".equals(prescription.get("status"))
            || ((BigDecimal)prescription.get("dispensed_quantity")).signum()!=0)
            throw new IllegalArgumentException("Substitution must be requested before any dispensing");
        Map<String,Object> substitute=db.queryForMap("""
            select id,active from pharmacy_medications where tenant_id=? and facility_id=? and id=? for update
            """,t,f,substituteMedicationId);
        if(!Boolean.TRUE.equals(substitute.get("active")) || substituteMedicationId.equals(prescription.get("medication_id")))
            throw new IllegalArgumentException("Select a different active medication from this facility");
        UUID id=db.queryForObject("""
            insert into pharmacy_substitution_requests(tenant_id,facility_id,patient_id,prescription_id,
              original_medication_id,substitute_medication_id,requested_by,reason,idempotency_key)
            select tenant_id,facility_id,patient_id,id,medication_id,?,?,?,?
            from pharmacy_prescriptions where tenant_id=? and facility_id=? and id=? returning id
            """,UUID.class,substituteMedicationId,u,note,key,t,f,prescriptionId);
        event(f,prescriptionId,"substitution.requested"); return id;
    }

    @Transactional
    public void decideSubstitution(UUID f,UUID requestId,String decision,String note) {
        UUID t=scope(f,"pharmacy.substitute.approve"),u=actor(t);
        String action=required(decision).toUpperCase(Locale.ROOT),decisionNote=required(note);
        if(!Set.of("APPROVE","REJECT").contains(action))
            throw new IllegalArgumentException("Decision must be APPROVE or REJECT");
        UUID prescriptionId=db.queryForObject("""
            select prescription_id from pharmacy_substitution_requests
            where tenant_id=? and facility_id=? and id=?
            """,UUID.class,t,f,requestId);
        Map<String,Object> prescription=lockPrescription(t,f,prescriptionId);
        Map<String,Object> request=db.queryForMap("""
            select id,prescription_id,status from pharmacy_substitution_requests
            where tenant_id=? and facility_id=? and id=? for update
            """,t,f,requestId);
        if(!u.equals(prescription.get("prescribed_by")))
            throw new AccessDeniedException("Only the original prescriber may approve or reject this substitution");
        if(!"PENDING".equals(request.get("status")))
            throw new IllegalArgumentException("Substitution request is no longer pending");
        if("APPROVE".equals(action) && (!"APPROVED".equals(prescription.get("status"))
            || ((BigDecimal)prescription.get("dispensed_quantity")).signum()!=0))
            throw new IllegalArgumentException("Substitution approval must precede dispensing");
        db.update("""
            update pharmacy_substitution_requests set status=?,decided_by=?,decided_at=now(),decision_note=?
            where tenant_id=? and facility_id=? and id=?
            ""","APPROVE".equals(action)?"APPROVED":"REJECTED",u,decisionNote,t,f,requestId);
        event(f,(UUID)request.get("prescription_id"),"substitution."+action.toLowerCase(Locale.ROOT));
    }

    @Transactional(readOnly=true)
    public List<Map<String,Object>> substitutionRequests(UUID f) {
        UUID t=scope(f,"pharmacy.read");
        return db.queryForList("""
            select s.id,s.patient_id,s.prescription_id,s.original_medication_id,s.substitute_medication_id,
              s.requested_by,s.reason,s.status,s.requested_at,s.decided_by,s.decided_at,s.decision_note,
              s.dispensed_by,s.dispensed_at,p.prescribed_by,p.status as prescription_status,
              original.name as original_name,original.strength as original_strength,
              substitute.name as substitute_name,substitute.strength as substitute_strength
            from pharmacy_substitution_requests s
            join pharmacy_prescriptions p on p.tenant_id=s.tenant_id and p.facility_id=s.facility_id and p.id=s.prescription_id
            join pharmacy_medications original on original.tenant_id=s.tenant_id and original.facility_id=s.facility_id and original.id=s.original_medication_id
            join pharmacy_medications substitute on substitute.tenant_id=s.tenant_id and substitute.facility_id=s.facility_id and substitute.id=s.substitute_medication_id
            join patient_facility_access a on a.tenant_id=s.tenant_id and a.facility_id=s.facility_id
              and a.patient_id=s.patient_id and a.access_status='ACTIVE'
            join patient_records pr on pr.tenant_id=s.tenant_id and pr.id=s.patient_id and pr.record_status='ACTIVE'
            where s.tenant_id=? and s.facility_id=?
            order by s.requested_at desc,s.id limit 100
            """,t,f);
    }

    @Transactional
    public void review(UUID f,UUID id,boolean approve,String note) {
        UUID t=scope(f,"pharmacy.review"),u=actor(t);
        var r=lockPrescription(t,f,id);
        if(!"PENDING".equals(r.get("status"))) throw new IllegalArgumentException("Prescription is not pending");
        if(u.equals(r.get("prescribed_by"))) throw new AccessDeniedException("Independent review required");
        db.update("update pharmacy_prescriptions set status=?,reviewed_by=?,reviewed_at=now(),review_note=? where tenant_id=? and facility_id=? and id=?",
            approve?"APPROVED":"REJECTED",u,required(note),t,f,id);
        event(f,id,approve?"review.approved":"review.rejected");
    }
    @Transactional
    public void cancelPrescription(UUID f,UUID id,String reason) {
        UUID t=scopeAny(f,"pharmacy.prescribe","pharmacy.review"),u=actor(t);
        var r=lockPrescription(t,f,id);
        if(!Set.of("PENDING","APPROVED").contains(r.get("status")))
            throw new IllegalArgumentException("Only unfilled pending or approved prescriptions can be cancelled");
        db.update("""
            update pharmacy_prescriptions set status='CANCELLED',cancelled_by=?,cancelled_at=now(),cancellation_reason=?
            where tenant_id=? and facility_id=? and id=?
            """,u,required(reason),t,f,id);
        event(f,id,"prescription.cancelled");
    }
    private Map<String,Object> lockLot(UUID t,UUID f,UUID lot) {
        return db.queryForMap("""
            select l.medication_id,l.expiry_date,l.expiry_date<current_date as expired,l.on_hand_quantity,
              l.unit_cost,l.cost_currency,m.active as medication_active
            from pharmacy_lots l join pharmacy_medications m on m.tenant_id=l.tenant_id
              and m.facility_id=l.facility_id and m.id=l.medication_id
            where l.tenant_id=? and l.facility_id=? and l.id=? for update of l,m
            """,t,f,lot);
    }
    private BigDecimal balance(UUID t,UUID f,UUID lot) {
        return db.queryForObject("""
            select coalesce(sum(case when kind in ('RECEIPT','ADJUST_IN') then quantity else -quantity end),0)
            from pharmacy_movements where tenant_id=? and facility_id=? and lot_id=?
            """,BigDecimal.class,t,f,lot);
    }
    private UUID movement(UUID t,UUID f,UUID lot,String kind,BigDecimal q,BigDecimal unitCost,
                          String costCurrency,UUID prescription,String reason,String key,UUID u) {
        return db.queryForObject("""
            insert into pharmacy_movements(tenant_id,facility_id,lot_id,kind,quantity,unit_cost,cost_currency,
              prescription_id,reason,idempotency_key,created_by)
            values(?,?,?,?,?,?,?,?,?,?,?) returning id
            """,UUID.class,t,f,lot,kind,q,unitCost,costCurrency,prescription,required(reason),required(key),u);
    }
    @Transactional
    public UUID stock(UUID f,UUID lot,String kind,BigDecimal quantity,String reason,String key) {
        UUID t=scope(f,"pharmacy.stock"),u=actor(t);
        if(!Set.of("RECEIPT","ADJUST_IN","ADJUST_OUT").contains(kind)) throw new IllegalArgumentException("Invalid stock movement");
        Map<String,Object> lotRow=lockLot(t,f,lot); positive(quantity);
        var existing=db.queryForList("select id,lot_id,kind,quantity,reason from pharmacy_movements where tenant_id=? and facility_id=? and idempotency_key=?",t,f,required(key));
        if(!existing.isEmpty()) {
            var e=existing.get(0);
            if(!lot.equals(e.get("lot_id")) || !kind.equals(e.get("kind")) || quantity.compareTo((BigDecimal)e.get("quantity"))!=0 || !required(reason).equals(e.get("reason")))
                throw new IllegalArgumentException("Idempotency key conflict");
            return (UUID)e.get("id");
        }
        if(kind.equals("ADJUST_OUT") && balance(t,f,lot).compareTo(quantity)<0) throw new IllegalArgumentException("Insufficient stock");
        BigDecimal unitCost="RECEIPT".equals(kind)?null:(BigDecimal)lotRow.get("unit_cost");
        UUID id=movement(t,f,lot,kind,quantity,unitCost,(String)lotRow.get("cost_currency"),null,reason,key,u);
        event(f,id,"stock.recorded"); return id;
    }
    @Transactional
    public UUID dispense(UUID f,UUID id,UUID lot,String key) {
        return dispense(f,id,lot,key,null);
    }
    @Transactional
    public UUID dispense(UUID f,UUID id,UUID lot,String key,BigDecimal requestedQuantity) {
        UUID t=scope(f,"pharmacy.dispense"),u=actor(t);
        // Match the database trigger lock order: lot first, prescription second.
        var l=lockLot(t,f,lot);
        var r=lockPrescription(t,f,id);
        String idempotency=required(key);
        var existing=db.queryForList("select id,lot_id,prescription_id,quantity,reason from pharmacy_movements where tenant_id=? and facility_id=? and idempotency_key=?",t,f,idempotency);
        if(!existing.isEmpty()) {
            var movement=existing.get(0);
            if(lot.equals(movement.get("lot_id")) && id.equals(movement.get("prescription_id"))
                && (requestedQuantity==null || requestedQuantity.compareTo((BigDecimal)movement.get("quantity"))==0)
                && "Prescription dispensing".equals(movement.get("reason"))) return (UUID)movement.get("id");
            throw new IllegalArgumentException("Dispense idempotency key conflict");
        }
        String state=(String)r.get("status");
        if(!Set.of("APPROVED","PARTIALLY_DISPENSED").contains(state))
            throw new IllegalArgumentException("Approved prescription with an outstanding quantity required");
        if(Boolean.TRUE.equals(l.get("expired")) || !Boolean.TRUE.equals(l.get("medication_active")))
            throw new IllegalArgumentException("An active medication in an unexpired lot is required");
        List<Map<String,Object>> activeSubstitutions=db.queryForList("""
            select id,substitute_medication_id,status from pharmacy_substitution_requests
            where tenant_id=? and facility_id=? and prescription_id=? and status in ('APPROVED','DISPENSED')
            for update
            """,t,f,id);
        UUID substitutionId=null;String substitutionStatus=null;
        if(!activeSubstitutions.isEmpty()) {
            Map<String,Object> substitution=activeSubstitutions.get(0);
            if(!l.get("medication_id").equals(substitution.get("substitute_medication_id")))
                throw new IllegalArgumentException("This prescription has a prescriber-approved substitute that must be dispensed");
            substitutionId=(UUID)substitution.get("id");
            substitutionStatus=(String)substitution.get("status");
        } else if(!r.get("medication_id").equals(l.get("medication_id"))) {
            throw new IllegalArgumentException("A different medication requires explicit original-prescriber approval");
        }
        BigDecimal prescribed=(BigDecimal)r.get("quantity");
        BigDecimal already=(BigDecimal)r.get("dispensed_quantity");
        BigDecimal remaining=prescribed.subtract(already);
        BigDecimal q=requestedQuantity==null?remaining:positive(requestedQuantity);
        if(q.compareTo(remaining)>0) throw new IllegalArgumentException("Dispense exceeds outstanding prescription quantity");
        if(balance(t,f,lot).compareTo(q)<0) throw new IllegalArgumentException("Insufficient stock");
        UUID movement=movement(t,f,lot,"DISPENSE",q,(BigDecimal)l.get("unit_cost"),(String)l.get("cost_currency"),id,"Prescription dispensing",idempotency,u);
        BigDecimal totalDispensed=already.add(q);
        String nextStatus=totalDispensed.compareTo(prescribed)>=0?"DISPENSED":"PARTIALLY_DISPENSED";
        db.update("update pharmacy_prescriptions set status=?,dispensed_quantity=?,dispensed_at=now(),dispensed_by=? where tenant_id=? and facility_id=? and id=?",
            nextStatus,totalDispensed,u,t,f,id);
        if(substitutionId!=null && "APPROVED".equals(substitutionStatus)) {
            db.update("""
                update pharmacy_substitution_requests set status='DISPENSED',dispensed_by=?,dispensed_at=now()
                where tenant_id=? and facility_id=? and id=? and status='APPROVED'
                """,u,t,f,substitutionId);
        }
        event(f,id,nextStatus.equals("DISPENSED")?"dispensed":"partially_dispensed");
        return movement;
    }
    @Transactional(readOnly=true)
    public List<Map<String,Object>> returnPolicies(UUID f) {
        UUID t=scope(f,"pharmacy.read");
        return db.queryForList("""
            select id,allow_restock_sealed_unopened,require_storage_integrity,status,created_by,
              approved_by,approved_at,approval_note
            from pharmacy_return_policies where tenant_id=? and facility_id=? order by created_at desc
            """,t,f);
    }

    @Transactional
    public UUID createReturnPolicy(UUID f,boolean allowRestockSealedUnopened,boolean requireStorageIntegrity) {
        UUID t=scope(f,"pharmacy.safety.manage"),u=actor(t);
        return db.queryForObject("""
            insert into pharmacy_return_policies(tenant_id,facility_id,allow_restock_sealed_unopened,
              require_storage_integrity,created_by)
            values(?,?,?,?,?) returning id
            """,UUID.class,t,f,allowRestockSealedUnopened,requireStorageIntegrity,u);
    }

    @Transactional
    public void retireReturnPolicy(UUID f,UUID policyId) {
        UUID t=scope(f,"pharmacy.return.policy.approve");
        actor(t);
        Map<String,Object> row=db.queryForMap("""
            select status,approved_by,approved_at,approval_note from pharmacy_return_policies
            where tenant_id=? and facility_id=? and id=? for update
            """,t,f,policyId);
        if(!"APPROVED".equals(row.get("status"))) throw new IllegalArgumentException("Only an approved return policy can be retired");
        db.update("""
            update pharmacy_return_policies set status='RETIRED',approved_by=?,approved_at=?,approval_note=?
            where tenant_id=? and facility_id=? and id=?
            """,row.get("approved_by"),row.get("approved_at"),row.get("approval_note"),t,f,policyId);
        event(f,policyId,"return_policy.retired");
    }

    @Transactional
    public void approveReturnPolicy(UUID f,UUID policyId,String note) {
        UUID t=scope(f,"pharmacy.return.policy.approve"),u=actor(t);
        Map<String,Object> row=db.queryForMap("""
            select status,created_by from pharmacy_return_policies
            where tenant_id=? and facility_id=? and id=? for update
            """,t,f,policyId);
        if(!"DRAFT".equals(row.get("status"))) throw new IllegalArgumentException("Only a draft return policy can be approved");
        if(u.equals(row.get("created_by"))) throw new AccessDeniedException("Independent pharmacist approval required");
        db.update("""
            update pharmacy_return_policies set status='APPROVED',approved_by=?,approved_at=now(),approval_note=?
            where tenant_id=? and facility_id=? and id=?
            """,u,required(note),t,f,policyId);
        event(f,policyId,"return_policy.approved");
    }

    @Transactional
    public UUID returnDispense(UUID f,UUID originalMovement,BigDecimal quantity,String reason,
        boolean confirmedUnadministered,String key) {
        return returnDispense(f,originalMovement,quantity,reason,confirmedUnadministered,
            "UNKNOWN",false,false,null,key);
    }

    @Transactional
    public UUID returnDispense(UUID f,UUID originalMovement,BigDecimal quantity,String reason,
        boolean confirmedUnadministered,String condition,boolean storageIntegrityConfirmed,
        boolean restockRequested,String restockApprovalNote,String key) {
        UUID t=scope(f,"pharmacy.return"),u=actor(t);
        String idempotency=required(key),returnReason=required(reason);
        if(!confirmedUnadministered) throw new IllegalArgumentException("Returned quantity must be confirmed unadministered");
        if(restockRequested && !auth.hasPermission(f,"pharmacy.return.policy.approve"))
            throw new AccessDeniedException("Only an authorized pharmacist may attest returned stock for restocking");
        String itemCondition=StringUtils.hasText(condition)?condition.trim().toUpperCase(Locale.ROOT):"UNKNOWN";
        if(!Set.of("SEALED_UNOPENED","OPENED","DAMAGED","TEMPERATURE_EXPOSED","UNKNOWN").contains(itemCondition))
            throw new IllegalArgumentException("Unsupported returned medication condition");
        db.query("select pg_advisory_xact_lock(hashtextextended(?,0))",rs->null,t+":"+f+":"+idempotency);
        BigDecimal amount=positive(quantity);
        var existing=db.queryForList("""
            select id,original_movement_id,quantity,reason,unadministered_confirmed,condition,disposition,
              storage_integrity_confirmed from pharmacy_dispense_returns
            where tenant_id=? and facility_id=? and idempotency_key=?
            """,t,f,idempotency);
        String disposition=restockRequested?"RESTOCKED":"QUARANTINED";
        if(!existing.isEmpty()) {
            var prior=existing.get(0);
            if(originalMovement.equals(prior.get("original_movement_id"))
               && amount.compareTo((BigDecimal)prior.get("quantity"))==0
               && returnReason.equals(prior.get("reason")) && Boolean.TRUE.equals(prior.get("unadministered_confirmed"))
               && itemCondition.equals(prior.get("condition")) && disposition.equals(prior.get("disposition"))
               && storageIntegrityConfirmed==Boolean.TRUE.equals(prior.get("storage_integrity_confirmed")))
                return (UUID)prior.get("id");
            throw new IllegalArgumentException("Dispense return idempotency key conflict");
        }
        Map<String,Object> original=db.queryForMap("""
            select lot_id,kind,quantity,unit_cost,cost_currency,created_by from pharmacy_movements
            where tenant_id=? and facility_id=? and id=?
            """,t,f,originalMovement);
        if(!"DISPENSE".equals(original.get("kind"))) throw new IllegalArgumentException("Original dispense movement required");
        UUID lot=(UUID)original.get("lot_id");
        lockLot(t,f,lot);
        db.queryForMap("select id from pharmacy_movements where tenant_id=? and facility_id=? and id=? for update",t,f,originalMovement);
        BigDecimal alreadyReturned=db.queryForObject("""
            select coalesce(sum(quantity),0) from pharmacy_dispense_returns
            where tenant_id=? and facility_id=? and original_movement_id=?
            """,BigDecimal.class,t,f,originalMovement);
        BigDecimal originalQuantity=(BigDecimal)original.get("quantity");
        BigDecimal alreadyAdministered=db.queryForObject("""
            select coalesce(sum(administered_quantity),0) from pharmacy_administration_events
            where tenant_id=? and facility_id=? and dispense_movement_id=? and outcome='ADMINISTERED'
            """,BigDecimal.class,t,f,originalMovement);
        if(alreadyReturned.add(alreadyAdministered).add(amount).compareTo(originalQuantity)>0)
            throw new IllegalArgumentException("Return exceeds the quantity not administered or previously returned");

        String movementKind="QUARANTINE_IN";
        String approvalNote=null;
        if(restockRequested) {
            List<Map<String,Object>> policies=db.queryForList("""
                select allow_restock_sealed_unopened,require_storage_integrity from pharmacy_return_policies
                where tenant_id=? and facility_id=? and status='APPROVED'
                """,t,f);
            if(policies.isEmpty()) throw new IllegalArgumentException("An approved facility return policy is required before restocking");
            Map<String,Object> policy=policies.get(0);
            if(!Boolean.TRUE.equals(policy.get("allow_restock_sealed_unopened")))
                throw new IllegalArgumentException("Facility policy does not permit returned stock to be restocked");
            if(!"SEALED_UNOPENED".equals(itemCondition))
                throw new IllegalArgumentException("Only sealed, unopened medication may be restocked");
            if(Boolean.TRUE.equals(policy.get("require_storage_integrity")) && !storageIntegrityConfirmed)
                throw new IllegalArgumentException("Storage integrity confirmation is required by facility policy");
            if(u.equals(original.get("created_by")))
                throw new AccessDeniedException("A different pharmacist must approve restocking than the original dispenser");
            Boolean expired=db.queryForObject("""
                select expiry_date<current_date from pharmacy_lots
                where tenant_id=? and facility_id=? and id=?
                """,Boolean.class,t,f,lot);
            if(Boolean.TRUE.equals(expired))
                throw new IllegalArgumentException("Expired returned medication cannot be restocked");
            movementKind="ADJUST_IN";
            approvalNote=required(restockApprovalNote);
        }
        UUID stockMovement=movement(t,f,lot,movementKind,amount,(BigDecimal)original.get("unit_cost"),
            (String)original.get("cost_currency"),null,
            "Return of dispense "+originalMovement+": "+returnReason,"DISPENSE-RETURN-"+idempotency,u);
        UUID returned=db.queryForObject("""
            insert into pharmacy_dispense_returns(tenant_id,facility_id,original_movement_id,return_movement_id,
              quantity,reason,idempotency_key,returned_by,unadministered_confirmed,condition,disposition,
              storage_integrity_confirmed,restock_approved_by,restock_approved_at,restock_approval_note)
            values(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?) returning id
            """,UUID.class,t,f,originalMovement,stockMovement,amount,returnReason,idempotency,u,
            confirmedUnadministered,itemCondition,disposition,storageIntegrityConfirmed,
            restockRequested?u:null,restockRequested?java.time.OffsetDateTime.now():null,approvalNote);
        event(f,returned,restockRequested?"dispense.returned.restocked":"dispense.returned.quarantined");
        return returned;
    }
    @Transactional(readOnly=true)
    public List<Map<String,Object>> inventory(UUID f) {
        UUID t=scope(f,"pharmacy.read");
        return db.queryForList("""
            select l.id,l.medication_id,m.name,l.lot_number,l.expiry_date,l.expiry_date<current_date as expired,
              coalesce(sum(case when v.kind in ('RECEIPT','ADJUST_IN') then v.quantity else -v.quantity end),0) as balance
            from pharmacy_lots l join pharmacy_medications m on m.tenant_id=l.tenant_id and m.facility_id=l.facility_id and m.id=l.medication_id
            left join pharmacy_movements v on v.tenant_id=l.tenant_id and v.facility_id=l.facility_id and v.lot_id=l.id
            where l.tenant_id=? and l.facility_id=? group by l.id,m.name order by l.expiry_date,l.id
            """,t,f);
    }
    @Transactional(readOnly=true)
    public List<Map<String,Object>> ledger(UUID f) {
        UUID t=scope(f,"pharmacy.read");
        return db.queryForList("select * from pharmacy_movements where tenant_id=? and facility_id=? order by created_at,id",t,f);
    }
    public record AdministrationInput(String outcome,BigDecimal quantity,String routeCode,String reason,String idempotencyKey) {}

}
