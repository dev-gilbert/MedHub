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
        UUID t=scope(f,"pharmacy.prescribe"),u=actor(t);
        String dose=required(doseInstruction),route=required(routeCode).toUpperCase(Locale.ROOT),
            frequency=required(frequencyInstruction),duration=required(durationInstruction);
        UUID id=db.queryForObject("""
            insert into pharmacy_prescriptions(tenant_id,facility_id,patient_id,encounter_id,medication_id,
              quantity,instructions,dose_instruction,route_code,frequency_instruction,duration_instruction,
              prescribed_by,signed_by,signed_at)
            select e.tenant_id,e.facility_id,e.patient_id,e.id,m.id,?,?,?,?,?,?,?, ?,now()
            from encounters e join pharmacy_medications m on m.tenant_id=e.tenant_id and m.facility_id=e.facility_id and m.id=? and m.active
            join patient_facility_access a on a.tenant_id=e.tenant_id and a.facility_id=e.facility_id and a.patient_id=e.patient_id and a.access_status='ACTIVE'
            join patient_records p on p.tenant_id=e.tenant_id and p.id=e.patient_id and p.record_status='ACTIVE'
            where e.tenant_id=? and e.facility_id=? and e.id=? and e.patient_id=? and e.status='IN_PROGRESS'
            returning id
            """,UUID.class,positive(quantity),required(instructions),dose,route,frequency,duration,u,u,
            medication,t,f,encounter,patient);
        event(f,id,"prescribed"); return id;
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
              coalesce(d.dispense_count,0) as dispense_count,
              coalesce(d.dispensed_quantity,0) as ledger_dispensed_quantity,
              coalesce(d.returned_quantity,0) as returned_quantity
            from pharmacy_prescriptions r
            join pharmacy_medications m on m.tenant_id=r.tenant_id and m.facility_id=r.facility_id and m.id=r.medication_id
            join patient_facility_access a on a.tenant_id=r.tenant_id and a.facility_id=r.facility_id
              and a.patient_id=r.patient_id and a.access_status='ACTIVE'
            join patient_records p on p.tenant_id=r.tenant_id and p.id=r.patient_id and p.record_status='ACTIVE'
            left join lateral (
              select count(*) as dispense_count,coalesce(sum(pm.quantity),0) as dispensed_quantity,
                coalesce((select sum(dr.quantity) from pharmacy_dispense_returns dr
                  join pharmacy_movements original on original.tenant_id=dr.tenant_id
                    and original.facility_id=dr.facility_id and original.id=dr.original_movement_id
                  where original.tenant_id=r.tenant_id and original.facility_id=r.facility_id
                    and original.prescription_id=r.id),0) as returned_quantity
              from pharmacy_movements pm
              where pm.tenant_id=r.tenant_id and pm.facility_id=r.facility_id
                and pm.prescription_id=r.id and pm.kind='DISPENSE'
            ) d on true
            where r.tenant_id=? and r.facility_id=? and r.patient_id=?
            order by r.prescribed_at desc,r.id
            """,t,f,patientId);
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
        return db.queryForMap("select medication_id,expiry_date,expiry_date<current_date as expired,on_hand_quantity,unit_cost,cost_currency from pharmacy_lots where tenant_id=? and facility_id=? and id=? for update",t,f,lot);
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
        if(!r.get("medication_id").equals(l.get("medication_id")) || Boolean.TRUE.equals(l.get("expired")))
            throw new IllegalArgumentException("Matching unexpired lot required");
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
        event(f,id,nextStatus.equals("DISPENSED")?"dispensed":"partially_dispensed");
        return movement;
    }
    @Transactional
    public UUID returnDispense(UUID f,UUID originalMovement,BigDecimal quantity,String reason,boolean confirmedUnadministered,String key) {
        UUID t=scope(f,"pharmacy.return"),u=actor(t);
        String idempotency=required(key),returnReason=required(reason);
        if(!confirmedUnadministered) throw new IllegalArgumentException("Returned quantity must be confirmed unadministered");
        db.query("select pg_advisory_xact_lock(hashtextextended(?,0))",rs->null,t+":"+f+":"+idempotency);
        BigDecimal amount=positive(quantity);
        var existing=db.queryForList("""
            select id,original_movement_id,quantity,reason,unadministered_confirmed from pharmacy_dispense_returns
            where tenant_id=? and facility_id=? and idempotency_key=?
            """,t,f,idempotency);
        if(!existing.isEmpty()) {
            var prior=existing.get(0);
            if(originalMovement.equals(prior.get("original_movement_id"))
               && amount.compareTo((BigDecimal)prior.get("quantity"))==0
               && returnReason.equals(prior.get("reason")) && Boolean.TRUE.equals(prior.get("unadministered_confirmed"))) return (UUID)prior.get("id");
            throw new IllegalArgumentException("Dispense return idempotency key conflict");
        }
        Map<String,Object> original=db.queryForMap("""
            select lot_id,kind,quantity,unit_cost,cost_currency from pharmacy_movements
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
        if(alreadyReturned.add(amount).compareTo(originalQuantity)>0)
            throw new IllegalArgumentException("Return exceeds the unreturned dispensed quantity");
        UUID stockMovement=movement(t,f,lot,"ADJUST_IN",amount,(BigDecimal)original.get("unit_cost"),
            (String)original.get("cost_currency"),null,
            "Return of dispense "+originalMovement+": "+returnReason,"DISPENSE-RETURN-"+idempotency,u);
        UUID returned=db.queryForObject("""
            insert into pharmacy_dispense_returns(tenant_id,facility_id,original_movement_id,return_movement_id,quantity,reason,idempotency_key,returned_by,unadministered_confirmed)
            values(?,?,?,?,?,?,?,?,?) returning id
            """,UUID.class,t,f,originalMovement,stockMovement,amount,returnReason,idempotency,u,confirmedUnadministered);
        event(f,returned,"dispense.returned");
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
}
