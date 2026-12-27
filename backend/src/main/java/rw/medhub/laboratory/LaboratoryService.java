package rw.medhub.laboratory;

import java.util.*;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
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
public class LaboratoryService {
    private final JdbcTemplate db;
    private final MedHubAuthorization auth;
    private final AuditEventService audit;
    public LaboratoryService(JdbcTemplate db, MedHubAuthorization auth, AuditEventService audit) {
        this.db=db; this.auth=auth; this.audit=audit;
    }
    private UUID scope(UUID facility,String permission) {
        UUID t=TenantContext.getTenantId();
        if(t==null || !auth.hasPermission(facility,permission)) throw new AccessDeniedException("Permission denied");
        return t;
    }
    private UUID actor(UUID tenant) {
        var a=SecurityContextHolder.getContext().getAuthentication();
        if(!(a instanceof JwtAuthenticationToken jwt) || jwt.getToken().getIssuer()==null)
            throw new AccessDeniedException("Authenticated identity required");
        return db.queryForObject("""
            select u.id from app_users u join tenant_memberships m on m.user_id=u.id
            where m.tenant_id=? and m.membership_status='ACTIVE' and u.status='ACTIVE'
              and u.identity_issuer=? and u.identity_subject=?
            """,UUID.class,tenant,jwt.getToken().getIssuer().toString(),jwt.getToken().getSubject());
    }
    private void event(UUID facility,UUID id,String action) {
        audit.record("lab."+action,"lab_case",id.toString(),AuditEventService.Outcome.SUCCESS,
            "LAB_WORKFLOW",null,facility,Map.of());
    }
    private static String required(String s) {
        if(!StringUtils.hasText(s)) throw new IllegalArgumentException("A non-empty value is required");
        return s.trim();
    }
    private Map<String,Object> lock(UUID t,UUID f,UUID id) {
        return db.queryForMap("""
            select c.status,c.order_id,c.specimen_reference from lab_cases c
            join clinical_orders o on o.tenant_id=c.tenant_id and o.facility_id=c.facility_id and o.id=c.order_id
            join patient_facility_access a on a.tenant_id=o.tenant_id and a.facility_id=o.facility_id
              and a.patient_id=o.patient_id and a.access_status='ACTIVE'
            join patient_records p on p.tenant_id=o.tenant_id and p.id=o.patient_id and p.record_status='ACTIVE'
            where c.tenant_id=? and c.facility_id=? and c.id=? for update of c
            """,t,f,id);
    }
    @Transactional(readOnly=true)
    public List<Map<String,Object>> catalogServices(UUID f) {
        UUID t=scope(f,"lab.read");
        return db.queryForList("""
            select s.id as service_id,s.service_code,s.display_name as service_name,
              v.id as service_version_id,v.version_number,v.effective_from
            from service_catalog s
            join service_catalog_versions v on v.tenant_id=s.tenant_id and v.facility_id=s.facility_id
              and v.service_id=s.id and v.effective_until is null
            where s.tenant_id=? and s.facility_id=? and s.category='LABORATORY'
            order by s.display_name,v.version_number desc
            """,t,f);
    }

    @Transactional(readOnly=true)
    public List<Map<String,Object>> catalog(UUID f) {
        UUID t=scope(f,"lab.read");
        return db.queryForList("""
            select v.id,v.service_id,v.service_version_id,v.version_number,v.test_code,v.display_name,
              v.specimen_type,v.result_type,v.unit,v.reference_range_text,v.reference_low,v.reference_high,
              v.critical_low,v.critical_high,v.effective_from,v.effective_to,v.status,
              v.created_by,v.approved_by,v.approved_at,v.approval_note,s.display_name as service_name
            from lab_test_catalog_versions v
            join service_catalog s on s.tenant_id=v.tenant_id and s.facility_id=v.facility_id and s.id=v.service_id
            where v.tenant_id=? and v.facility_id=? order by s.display_name,v.version_number desc
            """,t,f);
    }

    @Transactional
    public UUID createCatalogVersion(UUID f,CatalogVersionInput input) {
        UUID t=scope(f,"lab.catalog.manage"),user=actor(t);
        String type=required(input.resultType()).toUpperCase(Locale.ROOT);
        if(!Set.of("NUMERIC","TEXT","QUALITATIVE").contains(type))
            throw new IllegalArgumentException("Unsupported laboratory result type");
        String unit=StringUtils.hasText(input.unit())?input.unit().trim():null;
        if("NUMERIC".equals(type) && unit==null)
            throw new IllegalArgumentException("Numeric tests require an approved result unit");
        if(input.referenceLow()!=null && input.referenceHigh()!=null && input.referenceLow().compareTo(input.referenceHigh())>0)
            throw new IllegalArgumentException("Reference lower bound must not exceed upper bound");
        if(input.criticalLow()!=null && input.criticalHigh()!=null && input.criticalLow().compareTo(input.criticalHigh())>0)
            throw new IllegalArgumentException("Critical lower bound must not exceed upper bound");
        if(input.criticalLow()!=null && input.referenceLow()!=null && input.criticalLow().compareTo(input.referenceLow())>0)
            throw new IllegalArgumentException("Critical lower bound cannot exceed the reference lower bound");
        if(input.criticalHigh()!=null && input.referenceHigh()!=null && input.criticalHigh().compareTo(input.referenceHigh())<0)
            throw new IllegalArgumentException("Critical upper bound cannot be below the reference upper bound");
        db.queryForMap("""
            select id from service_catalog where tenant_id=? and facility_id=? and id=? and category='LABORATORY' for update
            """,t,f,input.serviceId());
        db.queryForObject("""
            select id from service_catalog_versions where tenant_id=? and facility_id=? and id=? and service_id=?
            """,UUID.class,t,f,input.serviceVersionId(),input.serviceId());
        Integer version=db.queryForObject("""
            select coalesce(max(version_number),0)+1 from lab_test_catalog_versions
            where tenant_id=? and facility_id=? and service_id=?
            """,Integer.class,t,f,input.serviceId());
        UUID id=db.queryForObject("""
            insert into lab_test_catalog_versions(tenant_id,facility_id,service_id,service_version_id,version_number,
              test_code,display_name,specimen_type,result_type,unit,reference_range_text,reference_low,reference_high,
              critical_low,critical_high,effective_from,effective_to,created_by)
            values(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?) returning id
            """,UUID.class,t,f,input.serviceId(),input.serviceVersionId(),version,required(input.testCode()),
            required(input.displayName()),required(input.specimenType()),type,unit,
            StringUtils.hasText(input.referenceRangeText())?input.referenceRangeText().trim():null,
            input.referenceLow(),input.referenceHigh(),input.criticalLow(),input.criticalHigh(),
            input.effectiveFrom()==null?LocalDate.now():input.effectiveFrom(),input.effectiveTo(),user);
        event(f,id,"catalog.drafted"); return id;
    }

    @Transactional(readOnly=true)
    public List<Map<String,Object>> referenceIntervals(UUID f,UUID catalogVersionId) {
        UUID t=scope(f,"lab.read");
        return db.queryForList("""
            select id,catalog_version_id,sex_code,age_min_days,age_max_days,unit,reference_range_text,
              reference_low,reference_high,critical_low,critical_high,created_by,created_at
            from lab_test_reference_intervals
            where tenant_id=? and facility_id=? and catalog_version_id=?
            order by sex_code,age_min_days
            """,t,f,catalogVersionId);
    }

    @Transactional
    public UUID addReferenceInterval(UUID f,UUID catalogVersionId,ReferenceIntervalInput input) {
        UUID t=scope(f,"lab.catalog.manage"),user=actor(t);
        Map<String,Object> parent=db.queryForMap("""
            select status,result_type,unit from lab_test_catalog_versions
            where tenant_id=? and facility_id=? and id=? for update
            """,t,f,catalogVersionId);
        if(!"DRAFT".equals(parent.get("status"))) throw new IllegalArgumentException("Reference intervals can only be added to a draft catalogue version");
        if(!"NUMERIC".equals(parent.get("result_type"))) throw new IllegalArgumentException("Reference intervals apply only to numeric tests");
        String sex=required(input.sexCode()).toUpperCase(Locale.ROOT);
        if(!Set.of("ANY","MALE","FEMALE","UNKNOWN").contains(sex)) throw new IllegalArgumentException("Unsupported reference interval sex code");
        int ageMin=input.ageMinDays()==null?0:input.ageMinDays();
        Integer ageMax=input.ageMaxDays();
        if(ageMin<0 || (ageMax!=null && ageMax<=ageMin)) throw new IllegalArgumentException("Age interval must be a non-empty range of days");
        String unit=required(input.unit());
        if(!unit.equals(parent.get("unit"))) throw new IllegalArgumentException("Reference interval unit must match the approved test unit");
        if(input.referenceLow()!=null && input.referenceHigh()!=null && input.referenceLow().compareTo(input.referenceHigh())>0)
            throw new IllegalArgumentException("Reference lower bound must not exceed upper bound");
        if(input.criticalLow()!=null && input.criticalHigh()!=null && input.criticalLow().compareTo(input.criticalHigh())>0)
            throw new IllegalArgumentException("Critical lower bound must not exceed upper bound");
        if(input.criticalLow()!=null && input.referenceLow()!=null && input.criticalLow().compareTo(input.referenceLow())>0)
            throw new IllegalArgumentException("Critical lower bound cannot exceed the reference lower bound");
        if(input.criticalHigh()!=null && input.referenceHigh()!=null && input.criticalHigh().compareTo(input.referenceHigh())<0)
            throw new IllegalArgumentException("Critical upper bound cannot be below the reference upper bound");
        UUID id=db.queryForObject("""
            insert into lab_test_reference_intervals(tenant_id,facility_id,catalog_version_id,sex_code,
              age_min_days,age_max_days,unit,reference_range_text,reference_low,reference_high,
              critical_low,critical_high,created_by)
            values(?,?,?,?,?,?,?,?,?,?,?,?,?) returning id
            """,UUID.class,t,f,catalogVersionId,sex,ageMin,ageMax,unit,
            StringUtils.hasText(input.referenceRangeText())?input.referenceRangeText().trim():null,
            input.referenceLow(),input.referenceHigh(),input.criticalLow(),input.criticalHigh(),user);
        event(f,catalogVersionId,"catalog.reference_interval.drafted");
        return id;
    }

    @Transactional
    public void approveCatalogVersion(UUID f,UUID id,String note) {
        UUID t=scope(f,"lab.catalog.approve"),user=actor(t);
        Map<String,Object> row=db.queryForMap("""
            select status,created_by from lab_test_catalog_versions
            where tenant_id=? and facility_id=? and id=? for update
            """,t,f,id);
        if(!"DRAFT".equals(row.get("status"))) throw new IllegalArgumentException("Only a draft catalogue version can be approved");
        if(user.equals(row.get("created_by"))) throw new AccessDeniedException("Independent clinical catalogue approval required");
        db.update("""
            update lab_test_catalog_versions set status='APPROVED',approved_by=?,approved_at=now(),approval_note=?
            where tenant_id=? and facility_id=? and id=?
            """,user,required(note),t,f,id);
        event(f,id,"catalog.approved");
    }

    @Transactional
    public void retireCatalogVersion(UUID f,UUID id,String note) {
        UUID t=scope(f,"lab.catalog.approve"),user=actor(t);
        Map<String,Object> row=db.queryForMap("""
            select status from lab_test_catalog_versions
            where tenant_id=? and facility_id=? and id=? for update
            """,t,f,id);
        if(!"APPROVED".equals(row.get("status"))) throw new IllegalArgumentException("Only an approved catalogue version can be retired");
        db.update("""
            update lab_test_catalog_versions set status='RETIRED',retired_by=?,retired_at=now(),retirement_note=?
            where tenant_id=? and facility_id=? and id=?
            """,user,required(note),t,f,id);
        event(f,id,"catalog.retired");
    }

    @Transactional
    public UUID register(UUID f,UUID order) {
        UUID t=scope(f,"lab.specimen"), user=actor(t);
        Map<String,Object> orderRow=db.queryForMap("""
            select o.service_id,o.service_version_id
            from clinical_orders o
            join service_catalog s on s.tenant_id=o.tenant_id and s.id=o.service_id and s.facility_id=o.facility_id
            join patient_facility_access a on a.tenant_id=o.tenant_id and a.facility_id=o.facility_id
              and a.patient_id=o.patient_id and a.access_status='ACTIVE'
            join patient_records p on p.tenant_id=o.tenant_id and p.id=o.patient_id and p.record_status='ACTIVE'
            where o.tenant_id=? and o.facility_id=? and o.id=? and s.category='LABORATORY'
              and o.status in ('AUTHORIZED','SCHEDULED','IN_PROGRESS')
            """,t,f,order);
        UUID catalogVersion=db.queryForObject("""
            select id from lab_test_catalog_versions
            where tenant_id=? and facility_id=? and service_id=? and service_version_id=?
              and status='APPROVED' and effective_from<=current_date
              and (effective_to is null or effective_to>=current_date)
            """,UUID.class,t,f,orderRow.get("service_id"),orderRow.get("service_version_id"));
        UUID id=db.queryForObject("""
            insert into lab_cases(tenant_id,facility_id,order_id,catalog_version_id,created_by)
            values(?,?,?,?,?) returning id
            """,UUID.class,t,f,order,catalogVersion,user);
        event(f,id,"registered"); return id;
    }
    @Transactional(readOnly=true)
    public Map<String,Object> turnaroundMetrics(UUID facility,LocalDate from,LocalDate to) {
        UUID tenant=scope(facility,"lab.read");
        if(from==null || to==null || from.isAfter(to) || to.isAfter(LocalDate.now()))
            throw new IllegalArgumentException("A valid completed date range is required");
        if(java.time.temporal.ChronoUnit.DAYS.between(from,to)>365)
            throw new IllegalArgumentException("Turnaround reporting range cannot exceed 366 days");
        return db.queryForMap("""
            SELECT count(*) AS total_cases,
              count(*) FILTER(WHERE c.status='FINAL') AS completed_cases,
              count(*) FILTER(WHERE c.status='REJECTED') AS rejected_cases,
              count(*) FILTER(WHERE c.status IN ('REQUESTED','COLLECTED','RECEIVED')) AS open_cases,
              coalesce(round(avg(extract(epoch from (c.collected_at-c.created_at))/60)::numeric,2),0) AS order_to_collection_avg_minutes,
              coalesce(round((percentile_cont(0.50) WITHIN GROUP(ORDER BY extract(epoch from (c.collected_at-c.created_at))/60) FILTER(WHERE c.collected_at IS NOT NULL))::numeric,2),0) AS order_to_collection_p50_minutes,
              coalesce(round(avg(extract(epoch from (c.received_at-c.collected_at))/60)::numeric,2),0) AS collection_to_receipt_avg_minutes,
              coalesce(round(avg(extract(epoch from (result.verified_at-c.received_at))/60)::numeric,2),0) AS receipt_to_verification_avg_minutes,
              count(*) FILTER(WHERE c.status='REQUESTED' AND c.created_at<now()-interval '2 hours') AS requested_over_two_hours,
              coalesce(round(max(extract(epoch from (now()-c.created_at))/60) FILTER(WHERE c.status='REQUESTED')::numeric,2),0) AS oldest_requested_age_minutes
            FROM lab_cases c
            LEFT JOIN LATERAL (
              SELECT max(r.verified_at) AS verified_at FROM lab_results r
              WHERE r.tenant_id=c.tenant_id AND r.facility_id=c.facility_id AND r.case_id=c.id
            ) result ON true
            WHERE c.tenant_id=? AND c.facility_id=? AND c.created_at>=? AND c.created_at<?::date+interval '1 day'
            """,tenant,facility,from,to);
    }
    @Transactional(readOnly=true)
    public List<Map<String,Object>> worklist(UUID f) {
        UUID t=scope(f,"lab.read");
        return db.queryForList("""
            select c.id,c.order_id,c.status,c.catalog_version_id,c.specimen_reference,c.collected_at,c.received_at,
              c.rejection_reason,c.collected_by,c.received_by,c.rejected_by,c.rejected_at,o.patient_id,o.order_number,o.priority_code,
              v.test_code,v.display_name as test_name,v.specimen_type,v.result_type,v.unit,
              case when ri.id is null then v.reference_range_text
                else coalesce(ri.reference_range_text,
                  concat(coalesce(ri.reference_low::text,''),' - ',coalesce(ri.reference_high::text,''),' ',ri.unit)) end
                as reference_range_text,
              case when ri.id is null then v.reference_low else ri.reference_low end as reference_low,
              case when ri.id is null then v.reference_high else ri.reference_high end as reference_high,
              case when ri.id is null then v.critical_low else ri.critical_low end as critical_low,
              case when ri.id is null then v.critical_high else ri.critical_high end as critical_high,
              ri.id as reference_interval_id,v.version_number as catalogue_version
            from lab_cases c join clinical_orders o on o.tenant_id=c.tenant_id and o.facility_id=c.facility_id and o.id=c.order_id
            join patient_records p on p.tenant_id=o.tenant_id and p.facility_id=o.facility_id and p.id=o.patient_id
            left join lab_test_catalog_versions v on v.tenant_id=c.tenant_id and v.facility_id=c.facility_id and v.id=c.catalog_version_id
            left join lateral (
              select i.* from lab_test_reference_intervals i
              where i.tenant_id=c.tenant_id and i.facility_id=c.facility_id and i.catalog_version_id=c.catalog_version_id
                and (
                  (p.date_of_birth is not null
                    and (i.sex_code=case when p.administrative_sex in ('MALE','FEMALE') then p.administrative_sex else 'UNKNOWN' end
                         or i.sex_code='ANY')
                    and i.age_min_days<=current_date-p.date_of_birth
                    and (i.age_max_days is null or i.age_max_days>current_date-p.date_of_birth))
                  or (p.date_of_birth is null and i.sex_code='ANY' and i.age_min_days=0 and i.age_max_days is null)
                )
              order by case when i.sex_code=case when p.administrative_sex in ('MALE','FEMALE') then p.administrative_sex else 'UNKNOWN' end
                then 0 else 1 end,i.age_min_days desc
              limit 1
            ) ri on true
            join patient_facility_access a on a.tenant_id=o.tenant_id and a.facility_id=o.facility_id
              and a.patient_id=o.patient_id and a.access_status='ACTIVE'
            where c.tenant_id=? and c.facility_id=? order by c.created_at,c.id
            """,t,f);
    }
    @Transactional
    public void specimen(UUID f,UUID id,String action,String detail) {
        UUID t=scope(f,"lab.specimen"), user=actor(t); Map<String,Object> row=lock(t,f,id);
        String state=(String)row.get("status");
        switch(action) {
            case "COLLECT" -> {
                if(!Set.of("REQUESTED","REJECTED").contains(state)) throw new IllegalArgumentException("Specimen cannot be collected or recollected");
                db.update("update lab_cases set status='COLLECTED',specimen_reference=?,collected_at=now(),collected_by=?,received_at=NULL,received_by=NULL,rejection_reason=NULL,rejected_at=NULL,rejected_by=NULL where tenant_id=? and facility_id=? and id=?",required(detail),user,t,f,id);
            }
            case "RECEIVE" -> {
                if(!state.equals("COLLECTED")) throw new IllegalArgumentException("Specimen cannot be received");
                db.update("update lab_cases set status='RECEIVED',received_at=now(),received_by=? where tenant_id=? and facility_id=? and id=?",user,t,f,id);
            }
            case "REJECT" -> {
                if(!Set.of("COLLECTED","RECEIVED").contains(state)) throw new IllegalArgumentException("Specimen cannot be rejected");
                db.update("update lab_cases set status='REJECTED',rejection_reason=?,rejected_by=?,rejected_at=now() where tenant_id=? and facility_id=? and id=?",required(detail),user,t,f,id);
            }
            default -> throw new IllegalArgumentException("Unsupported specimen action");
        }
        event(f,id,"specimen."+action.toLowerCase(Locale.ROOT));
    }
    private ResultData prepareResult(UUID tenant,UUID facility,UUID caseId,String result,BigDecimal numericValue,
        String suppliedUnit,boolean manualCritical,String manualCriticalReason) {
        Map<String,Object> catalog=db.queryForMap("""
            select v.id as catalog_version_id,v.result_type,v.unit,v.reference_range_text,
              v.reference_low,v.reference_high,v.critical_low,v.critical_high,
              p.date_of_birth,p.administrative_sex
            from lab_cases c
            join lab_test_catalog_versions v on v.tenant_id=c.tenant_id
              and v.facility_id=c.facility_id and v.id=c.catalog_version_id
            join clinical_orders o on o.tenant_id=c.tenant_id and o.facility_id=c.facility_id and o.id=c.order_id
            join patient_records p on p.tenant_id=o.tenant_id and p.facility_id=o.facility_id
              and p.id=o.patient_id
            where c.tenant_id=? and c.facility_id=? and c.id=?
            """,tenant,facility,caseId);
        String type=(String)catalog.get("result_type");
        String text;
        BigDecimal numeric=null;
        String unit=null;
        String flag="UNSPECIFIED";
        boolean autoCritical=false;
        String autoReason=null;
        String reference=(String)catalog.get("reference_range_text");
        UUID referenceIntervalId=null;
        BigDecimal referenceLow=(BigDecimal)catalog.get("reference_low");
        BigDecimal referenceHigh=(BigDecimal)catalog.get("reference_high");
        BigDecimal criticalLow=(BigDecimal)catalog.get("critical_low");
        BigDecimal criticalHigh=(BigDecimal)catalog.get("critical_high");
        if("NUMERIC".equals(type)) {
            Object dobValue=catalog.get("date_of_birth");
            LocalDate dob=dobValue instanceof java.sql.Date date?date.toLocalDate():
                dobValue instanceof LocalDate date?date:null;
            Long ageLong=dob==null?null:ChronoUnit.DAYS.between(dob,LocalDate.now());
            Integer ageDays=ageLong==null || ageLong<0 || ageLong>Integer.MAX_VALUE?null:ageLong.intValue();
            String administrativeSex=String.valueOf(catalog.get("administrative_sex"));
            String sexCode=Set.of("MALE","FEMALE").contains(administrativeSex)?administrativeSex:"UNKNOWN";
            List<Map<String,Object>> intervals;
            if(ageDays==null) {
                intervals=db.queryForList("""
                    select id,unit,reference_range_text,reference_low,reference_high,critical_low,critical_high
                    from lab_test_reference_intervals
                    where tenant_id=? and facility_id=? and catalog_version_id=?
                      and sex_code='ANY' and age_min_days=0 and age_max_days is null
                    limit 1
                    """,tenant,facility,catalog.get("catalog_version_id"));
            } else {
                intervals=db.queryForList("""
                    select id,unit,reference_range_text,reference_low,reference_high,critical_low,critical_high
                    from lab_test_reference_intervals
                    where tenant_id=? and facility_id=? and catalog_version_id=?
                      and (sex_code=? or sex_code='ANY')
                      and age_min_days<=? and (age_max_days is null or age_max_days>?)
                    order by case when sex_code=? then 0 else 1 end,age_min_days desc
                    limit 1
                    """,tenant,facility,catalog.get("catalog_version_id"),sexCode,ageDays,ageDays,sexCode);
            }
            if(!intervals.isEmpty()) {
                Map<String,Object> interval=intervals.get(0);
                referenceIntervalId=(UUID)interval.get("id");
                if(!Objects.equals(interval.get("unit"),catalog.get("unit")))
                    throw new IllegalStateException("Approved reference interval unit differs from the pinned test unit");
                referenceLow=(BigDecimal)interval.get("reference_low");
                referenceHigh=(BigDecimal)interval.get("reference_high");
                criticalLow=(BigDecimal)interval.get("critical_low");
                criticalHigh=(BigDecimal)interval.get("critical_high");
                reference=(String)interval.get("reference_range_text");
            }
            if(numericValue==null) throw new IllegalArgumentException("A numeric result is required for this test");
            String expectedUnit=(String)catalog.get("unit");
            String supplied=required(suppliedUnit);
            if(expectedUnit.equals(supplied)) {
                numeric=numericValue;
            } else {
                List<Map<String,Object>> conversions=db.queryForList("""
                    select multiplier,offset_value from lab_unit_conversions
                    where tenant_id=? and facility_id=? and catalog_version_id=?
                      and from_unit=? and to_unit=? and status='APPROVED'
                    """,tenant,facility,catalog.get("catalog_version_id"),supplied,expectedUnit);
                if(conversions.size()!=1)
                    throw new IllegalArgumentException("No independently approved unit conversion exists for this test and supplied unit");
                Map<String,Object> conversion=conversions.get(0);
                BigDecimal multiplier=(BigDecimal)conversion.get("multiplier");
                BigDecimal offset=(BigDecimal)conversion.get("offset_value");
                numeric=numericValue.multiply(multiplier).add(offset).setScale(4,java.math.RoundingMode.HALF_UP);
            }
            unit=expectedUnit;
            text=numeric.stripTrailingZeros().toPlainString();
            if(criticalLow!=null && numeric.compareTo(criticalLow)<0) {
                flag="CRITICAL_LOW";autoCritical=true;
                autoReason="Result "+text+" "+unit+" is below approved critical lower limit "+criticalLow;
            } else if(criticalHigh!=null && numeric.compareTo(criticalHigh)>0) {
                flag="CRITICAL_HIGH";autoCritical=true;
                autoReason="Result "+text+" "+unit+" is above approved critical upper limit "+criticalHigh;
            } else if(referenceLow!=null && numeric.compareTo(referenceLow)<0) flag="LOW";
            else if(referenceHigh!=null && numeric.compareTo(referenceHigh)>0) flag="HIGH";
            else if(referenceLow!=null || referenceHigh!=null) flag="NORMAL";
            if(!StringUtils.hasText(reference) && (referenceLow!=null || referenceHigh!=null)) {
                reference=(referenceLow==null?"":referenceLow.toPlainString())+" - "+
                    (referenceHigh==null?"":referenceHigh.toPlainString())+" "+unit;
            }
        } else {
            if(numericValue!=null || StringUtils.hasText(suppliedUnit))
                throw new IllegalArgumentException("Text and qualitative tests do not accept numeric values or units");
            text=required(result);
        }
        boolean critical=manualCritical||autoCritical;
        String reason=null;
        if(manualCritical) {
            reason=required(manualCriticalReason);
            if(!autoCritical) flag="CRITICAL";
        } else if(autoCritical) reason=autoReason;
        else if(StringUtils.hasText(manualCriticalReason))
            throw new IllegalArgumentException("A critical-result reason requires a critical flag");
        return new ResultData(text,numeric,unit,reference,flag,referenceIntervalId,referenceLow,referenceHigh,
            criticalLow,criticalHigh,critical,reason);
    }

    @Transactional
    public void draft(UUID f,UUID id,String result) {
        draft(f,id,result,null,null,false,null);
    }
    @Transactional
    public void draft(UUID f,UUID id,String result,boolean criticalFlag,String criticalReason) {
        draft(f,id,result,null,null,criticalFlag,criticalReason);
    }
    @Transactional
    public void draft(UUID f,UUID id,String result,BigDecimal numericValue,String unit,boolean criticalFlag,String criticalReason) {
        UUID t=scope(f,"lab.enter"), user=actor(t);
        if(!"RECEIVED".equals(lock(t,f,id).get("status"))) throw new IllegalArgumentException("Received specimen required");
        ResultData data=prepareResult(t,f,id,result,numericValue,unit,criticalFlag,criticalReason);
        db.update("""
            insert into lab_drafts(tenant_id,facility_id,case_id,result_text,result_numeric,result_unit,
              reference_range_snapshot,result_flag,reference_interval_id,reference_low_snapshot,reference_high_snapshot,
              critical_low_snapshot,critical_high_snapshot,entered_by,critical_flag,critical_reason)
            values(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
            on conflict(tenant_id,facility_id,case_id) do update set result_text=excluded.result_text,
              result_numeric=excluded.result_numeric,result_unit=excluded.result_unit,
              reference_range_snapshot=excluded.reference_range_snapshot,result_flag=excluded.result_flag,
              reference_interval_id=excluded.reference_interval_id,reference_low_snapshot=excluded.reference_low_snapshot,
              reference_high_snapshot=excluded.reference_high_snapshot,critical_low_snapshot=excluded.critical_low_snapshot,
              critical_high_snapshot=excluded.critical_high_snapshot,entered_by=excluded.entered_by,entered_at=now(),
              critical_flag=excluded.critical_flag,critical_reason=excluded.critical_reason
            """,t,f,id,data.text(),data.numeric(),data.unit(),data.referenceRange(),data.flag(),data.referenceIntervalId(),
            data.referenceLow(),data.referenceHigh(),data.criticalLow(),data.criticalHigh(),user,data.critical(),data.criticalReason());
        event(f,id,data.critical()?"drafted.critical":"drafted");
    }
    @Transactional
    public UUID verify(UUID f,UUID id) {
        UUID t=scope(f,"lab.verify"), user=actor(t);
        Map<String,Object> specimen=lock(t,f,id);
        if(!"RECEIVED".equals(specimen.get("status"))) throw new IllegalArgumentException("Received specimen required");
        Map<String,Object> d=db.queryForMap("select result_text,result_numeric,result_unit,reference_range_snapshot,result_flag,reference_interval_id,reference_low_snapshot,reference_high_snapshot,critical_low_snapshot,critical_high_snapshot,entered_by,critical_flag,critical_reason from lab_drafts where tenant_id=? and facility_id=? and case_id=?",t,f,id);
        if(user.equals(d.get("entered_by"))) throw new AccessDeniedException("Independent verification required");
        UUID result=db.queryForObject("""
            insert into lab_results(tenant_id,facility_id,case_id,result_text,result_numeric,result_unit,
              reference_range_snapshot,result_flag,reference_interval_id,reference_low_snapshot,reference_high_snapshot,
              critical_low_snapshot,critical_high_snapshot,entered_by,verified_by,critical_flag,critical_reason)
            values(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?) returning id
            """,UUID.class,t,f,id,d.get("result_text"),d.get("result_numeric"),d.get("result_unit"),
            d.get("reference_range_snapshot"),d.get("result_flag"),d.get("reference_interval_id"),
            d.get("reference_low_snapshot"),d.get("reference_high_snapshot"),d.get("critical_low_snapshot"),
            d.get("critical_high_snapshot"),d.get("entered_by"),user,d.get("critical_flag"),d.get("critical_reason"));
        if(Boolean.TRUE.equals(d.get("critical_flag"))) createCriticalNotification(t,f,id,result);
        db.update("update lab_cases set status='FINAL' where tenant_id=? and facility_id=? and id=?",t,f,id);
        db.update("delete from lab_drafts where tenant_id=? and facility_id=? and case_id=?",t,f,id);
        event(f,id,Boolean.TRUE.equals(d.get("critical_flag"))?"verified.critical":"verified"); return result;
    }
    @Transactional(readOnly=true)
    public List<Map<String,Object>> results(UUID f,UUID id) {
        UUID t=scope(f,"lab.read");
        return db.queryForList("""
            select r.id,r.result_text,r.result_numeric,r.result_unit,r.reference_range_snapshot,r.result_flag,
              r.reference_interval_id,r.reference_low_snapshot,r.reference_high_snapshot,
              r.critical_low_snapshot,r.critical_high_snapshot,
              r.entered_by,r.entered_at,r.verified_by,r.verified_at,r.amends_id,r.amendment_reason,r.critical_flag,r.critical_reason
            from lab_results r join lab_cases c on c.tenant_id=r.tenant_id and c.facility_id=r.facility_id and c.id=r.case_id
            join clinical_orders o on o.tenant_id=c.tenant_id and o.facility_id=c.facility_id and o.id=c.order_id
            join patient_facility_access a on a.tenant_id=o.tenant_id and a.facility_id=o.facility_id
              and a.patient_id=o.patient_id and a.access_status='ACTIVE'
            where r.tenant_id=? and r.facility_id=? and r.case_id=? order by r.verified_at,r.id
            """,t,f,id);
    }
    @Transactional
    public void amendmentDraft(UUID f,UUID id,String result,String reason) {
        amendmentDraft(f,id,result,reason,null,null,false,null);
    }
    @Transactional
    public void amendmentDraft(UUID f,UUID id,String result,String reason,boolean criticalFlag,String criticalReason) {
        amendmentDraft(f,id,result,reason,null,null,criticalFlag,criticalReason);
    }
    @Transactional
    public void amendmentDraft(UUID f,UUID id,String result,String reason,BigDecimal numericValue,String unit,
        boolean criticalFlag,String criticalReason) {
        UUID t=scope(f,"lab.enter"),user=actor(t);
        if(!"FINAL".equals(lock(t,f,id).get("status"))) throw new IllegalArgumentException("Final result required");
        ResultData data=prepareResult(t,f,id,result,numericValue,unit,criticalFlag,criticalReason);
        UUID latest=db.queryForObject("""
            select r.id from lab_results r where r.tenant_id=? and r.facility_id=? and r.case_id=?
            and not exists(select 1 from lab_results n where n.amends_id=r.id)
            """,UUID.class,t,f,id);
        db.update("""
            insert into lab_drafts(tenant_id,facility_id,case_id,result_text,result_numeric,result_unit,
              reference_range_snapshot,result_flag,reference_interval_id,reference_low_snapshot,reference_high_snapshot,
              critical_low_snapshot,critical_high_snapshot,entered_by,amends_id,amendment_reason,critical_flag,critical_reason)
            values(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?) on conflict(tenant_id,facility_id,case_id) do update
            set result_text=excluded.result_text,result_numeric=excluded.result_numeric,result_unit=excluded.result_unit,
                reference_range_snapshot=excluded.reference_range_snapshot,result_flag=excluded.result_flag,
                reference_interval_id=excluded.reference_interval_id,reference_low_snapshot=excluded.reference_low_snapshot,
                reference_high_snapshot=excluded.reference_high_snapshot,critical_low_snapshot=excluded.critical_low_snapshot,
                critical_high_snapshot=excluded.critical_high_snapshot,entered_by=excluded.entered_by,entered_at=now(),
                amends_id=excluded.amends_id,amendment_reason=excluded.amendment_reason,
                critical_flag=excluded.critical_flag,critical_reason=excluded.critical_reason
            """,t,f,id,data.text(),data.numeric(),data.unit(),data.referenceRange(),data.flag(),data.referenceIntervalId(),
            data.referenceLow(),data.referenceHigh(),data.criticalLow(),data.criticalHigh(),user,latest,
            required(reason),data.critical(),data.criticalReason());
        event(f,id,data.critical()?"amendment.drafted.critical":"amendment.drafted");
    }
    @Transactional
    public UUID verifyAmendment(UUID f,UUID id) {
        UUID t=scope(f,"lab.verify"),user=actor(t);
        if(!"FINAL".equals(lock(t,f,id).get("status"))) throw new IllegalArgumentException("Final result required");
        var d=db.queryForMap("select result_text,result_numeric,result_unit,reference_range_snapshot,result_flag,reference_interval_id,reference_low_snapshot,reference_high_snapshot,critical_low_snapshot,critical_high_snapshot,entered_by,amends_id,amendment_reason,critical_flag,critical_reason from lab_drafts where tenant_id=? and facility_id=? and case_id=? and amends_id is not null",t,f,id);
        if(user.equals(d.get("entered_by"))) throw new AccessDeniedException("Independent verification required");
        UUID result=db.queryForObject("""
            insert into lab_results(tenant_id,facility_id,case_id,result_text,result_numeric,result_unit,
              reference_range_snapshot,result_flag,reference_interval_id,reference_low_snapshot,reference_high_snapshot,
              critical_low_snapshot,critical_high_snapshot,entered_by,verified_by,amends_id,amendment_reason,
              critical_flag,critical_reason)
            values(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?) returning id
            """,UUID.class,t,f,id,d.get("result_text"),d.get("result_numeric"),d.get("result_unit"),
            d.get("reference_range_snapshot"),d.get("result_flag"),d.get("reference_interval_id"),
            d.get("reference_low_snapshot"),d.get("reference_high_snapshot"),d.get("critical_low_snapshot"),
            d.get("critical_high_snapshot"),d.get("entered_by"),user,d.get("amends_id"),
            d.get("amendment_reason"),d.get("critical_flag"),d.get("critical_reason"));
        if(Boolean.TRUE.equals(d.get("critical_flag"))) createCriticalNotification(t,f,id,result);
        db.update("delete from lab_drafts where tenant_id=? and facility_id=? and case_id=?",t,f,id);
        event(f,id,Boolean.TRUE.equals(d.get("critical_flag"))?"amendment.verified.critical":"amendment.verified"); return result;
    }

    @Transactional
    public UUID createUnitConversion(UUID f,UUID catalogVersionId,UnitConversionInput input) {
        UUID t=scope(f,"lab.catalog.manage"),user=actor(t);
        return db.queryForObject("""
            insert into lab_unit_conversions(tenant_id,facility_id,catalog_version_id,from_unit,to_unit,
              multiplier,offset_value,created_by)
            values(?,?,?,?,?,?,?,?) returning id
            """,UUID.class,t,f,catalogVersionId,required(input.fromUnit()),required(input.toUnit()),
            input.multiplier(),input.offsetValue()==null?BigDecimal.ZERO:input.offsetValue(),user);
    }

    @Transactional(readOnly=true)
    public List<Map<String,Object>> unitConversions(UUID f,UUID catalogVersionId) {
        UUID t=scope(f,"lab.read");
        return db.queryForList("""
            select id,catalog_version_id,from_unit,to_unit,multiplier,offset_value,status,
              created_by,approved_by,approved_at,approval_note
            from lab_unit_conversions
            where tenant_id=? and facility_id=? and catalog_version_id=?
            order by from_unit,to_unit
            """,t,f,catalogVersionId);
    }

    @Transactional
    public void approveUnitConversion(UUID f,UUID id,String note) {
        UUID t=scope(f,"lab.catalog.approve"),user=actor(t);
        Map<String,Object> row=db.queryForMap("""
            select status,created_by from lab_unit_conversions
            where tenant_id=? and facility_id=? and id=? for update
            """,t,f,id);
        if(!"DRAFT".equals(row.get("status"))) throw new IllegalArgumentException("Only a draft unit conversion can be approved");
        if(user.equals(row.get("created_by"))) throw new AccessDeniedException("Independent unit conversion approval required");
        db.update("""
            update lab_unit_conversions set status='APPROVED',approved_by=?,approved_at=now(),approval_note=?
            where tenant_id=? and facility_id=? and id=?
            """,user,required(note),t,f,id);
        event(f,id,"catalog.unit_conversion.approved");
    }

    @Transactional
    public UUID createPanel(UUID f,String panelCode,String displayName) {
        UUID t=scope(f,"lab.catalog.manage"),user=actor(t);
        Integer version=db.queryForObject("""
            select coalesce(max(version_number),0)+1 from lab_test_panels
            where tenant_id=? and facility_id=? and panel_code=?
            """,Integer.class,t,f,required(panelCode).toUpperCase(Locale.ROOT));
        return db.queryForObject("""
            insert into lab_test_panels(tenant_id,facility_id,panel_code,version_number,display_name,created_by)
            values(?,?,?,?,?,?) returning id
            """,UUID.class,t,f,panelCode.trim().toUpperCase(Locale.ROOT),version,required(displayName),user);
    }

    @Transactional
    public UUID addPanelItem(UUID f,UUID panelId,UUID catalogVersionId,int displayOrder,boolean required) {
        UUID t=scope(f,"lab.catalog.manage");
        if(displayOrder<1) throw new IllegalArgumentException("Panel item order must be positive");
        return db.queryForObject("""
            insert into lab_test_panel_items(tenant_id,facility_id,panel_id,catalog_version_id,display_order,required)
            values(?,?,?,?,?,?) returning id
            """,UUID.class,t,f,panelId,catalogVersionId,displayOrder,required);
    }

    @Transactional
    public void approvePanel(UUID f,UUID panelId,String note) {
        UUID t=scope(f,"lab.catalog.approve"),user=actor(t);
        Map<String,Object> row=db.queryForMap("""
            select status,created_by from lab_test_panels
            where tenant_id=? and facility_id=? and id=? for update
            """,t,f,panelId);
        if(!"DRAFT".equals(row.get("status"))) throw new IllegalArgumentException("Only a draft panel can be approved");
        if(user.equals(row.get("created_by"))) throw new AccessDeniedException("Independent panel approval required");
        Integer count=db.queryForObject("""
            select count(*) from lab_test_panel_items where tenant_id=? and facility_id=? and panel_id=?
            """,Integer.class,t,f,panelId);
        if(count==null || count<1) throw new IllegalArgumentException("A laboratory panel must contain at least one approved test");
        db.update("""
            update lab_test_panels set status='APPROVED',approved_by=?,approved_at=now(),approval_note=?
            where tenant_id=? and facility_id=? and id=?
            """,user,required(note),t,f,panelId);
        event(f,panelId,"panel.approved");
    }

    @Transactional(readOnly=true)
    public List<Map<String,Object>> panels(UUID f) {
        UUID t=scope(f,"lab.read");
        return db.queryForList("""
            select p.id,p.panel_code,p.version_number,p.display_name,p.status,p.approved_by,p.approved_at,
              count(i.id) as test_count
            from lab_test_panels p left join lab_test_panel_items i
              on i.tenant_id=p.tenant_id and i.facility_id=p.facility_id and i.panel_id=p.id
            where p.tenant_id=? and p.facility_id=?
            group by p.id order by p.panel_code,p.version_number desc
            """,t,f);
    }

    private void createCriticalNotification(UUID tenant,UUID facility,UUID caseId,UUID resultId) {
        UUID recipient=db.queryForObject("""
            select o.ordered_by from lab_cases c
            join clinical_orders o on o.tenant_id=c.tenant_id and o.facility_id=c.facility_id and o.id=c.order_id
            where c.tenant_id=? and c.facility_id=? and c.id=?
            """,UUID.class,tenant,facility,caseId);
        db.update("""
            insert into lab_critical_notifications(tenant_id,facility_id,case_id,result_id,recipient_user_id)
            values(?,?,?,?,?)
            """,tenant,facility,caseId,resultId,recipient);
    }

    @Transactional(readOnly=true)
    public List<Map<String,Object>> criticalNotifications(UUID f) {
        UUID t=scope(f,"lab.read"),user=actor(t);
        return db.queryForList("""
            select n.id,case when escalation.acknowledged_at is not null then 'ACKNOWLEDGED' else n.status end as status,
              n.created_at,coalesce(n.acknowledged_by,escalation.acknowledged_by) as acknowledged_by,
              coalesce(n.acknowledged_at,escalation.acknowledged_at) as acknowledged_at,
              coalesce(n.acknowledgement_note,escalation.acknowledgement_note) as acknowledgement_note,
              r.result_text,r.critical_reason,c.id as case_id,o.order_number,o.patient_id
            from lab_critical_notifications n
            left join lateral (
              select e.acknowledged_by,e.acknowledged_at,e.acknowledgement_note
              from lab_critical_escalation_events e
              where e.tenant_id=n.tenant_id and e.facility_id=n.facility_id
                and e.notification_id=n.id and e.status='ACKNOWLEDGED'
              order by e.acknowledged_at limit 1
            ) escalation on true
            join lab_results r on r.tenant_id=n.tenant_id and r.facility_id=n.facility_id and r.id=n.result_id
            join lab_cases c on c.tenant_id=n.tenant_id and c.facility_id=n.facility_id and c.id=n.case_id
            join clinical_orders o on o.tenant_id=c.tenant_id and o.facility_id=c.facility_id and o.id=c.order_id
            join patient_facility_access a on a.tenant_id=o.tenant_id and a.facility_id=o.facility_id
              and a.patient_id=o.patient_id and a.access_status='ACTIVE'
            join patient_records p on p.tenant_id=o.tenant_id and p.id=o.patient_id and p.record_status='ACTIVE'
            where n.tenant_id=? and n.facility_id=? and n.recipient_user_id=?
            order by n.created_at desc,n.id
            """,t,f,user);
    }

    @Transactional
    public void acknowledgeCritical(UUID f,UUID notificationId,String note) {
        UUID t=scope(f,"lab.critical.acknowledge"),user=actor(t);
        if(!StringUtils.hasText(note)||note.trim().length()<5)
            throw new IllegalArgumentException("A clinical acknowledgement note is required");
        Map<String,Object> row=db.queryForMap("""
            select n.case_id,n.recipient_user_id,n.status,
              exists(select 1 from lab_critical_escalation_events e
                where e.tenant_id=n.tenant_id and e.facility_id=n.facility_id
                  and e.notification_id=n.id and e.status='ACKNOWLEDGED') as escalation_acknowledged
            from lab_critical_notifications n
            join lab_cases c on c.tenant_id=n.tenant_id and c.facility_id=n.facility_id and c.id=n.case_id
            join clinical_orders o on o.tenant_id=c.tenant_id and o.facility_id=c.facility_id and o.id=c.order_id
            join patient_facility_access a on a.tenant_id=o.tenant_id and a.facility_id=o.facility_id
              and a.patient_id=o.patient_id and a.access_status='ACTIVE'
            join patient_records p on p.tenant_id=o.tenant_id and p.id=o.patient_id and p.record_status='ACTIVE'
            where n.tenant_id=? and n.facility_id=? and n.id=? for update of n
            """,t,f,notificationId);
        if(!user.equals(row.get("recipient_user_id")))
            throw new AccessDeniedException("Only the assigned ordering clinician may acknowledge this critical result");
        if(Boolean.TRUE.equals(row.get("escalation_acknowledged")))
            throw new IllegalArgumentException("A backup escalation recipient has already acknowledged this critical result");
        if(!"PENDING".equals(row.get("status")))
            throw new IllegalArgumentException("Critical result has already been acknowledged");
        db.update("""
            update lab_critical_notifications set status='ACKNOWLEDGED',acknowledged_by=?,
              acknowledged_at=now(),acknowledgement_note=?
            where tenant_id=? and facility_id=? and id=?
            """,user,note.trim(),t,f,notificationId);
        event(f,(UUID)row.get("case_id"),"critical.acknowledged");
    }

    public record CatalogVersionInput(UUID serviceId,UUID serviceVersionId,String testCode,String displayName,
        String specimenType,String resultType,String unit,String referenceRangeText,
        BigDecimal referenceLow,BigDecimal referenceHigh,BigDecimal criticalLow,BigDecimal criticalHigh,
        LocalDate effectiveFrom,LocalDate effectiveTo) {}
    public record ReferenceIntervalInput(String sexCode,Integer ageMinDays,Integer ageMaxDays,String unit,
        String referenceRangeText,BigDecimal referenceLow,BigDecimal referenceHigh,
        BigDecimal criticalLow,BigDecimal criticalHigh) {}

    public record UnitConversionInput(String fromUnit,String toUnit,BigDecimal multiplier,BigDecimal offsetValue) {}

    private record ResultData(String text,BigDecimal numeric,String unit,String referenceRange,String flag,
        UUID referenceIntervalId,BigDecimal referenceLow,BigDecimal referenceHigh,
        BigDecimal criticalLow,BigDecimal criticalHigh,boolean critical,String criticalReason) {}

}
