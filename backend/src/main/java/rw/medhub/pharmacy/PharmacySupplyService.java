package rw.medhub.pharmacy;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.util.*;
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
public class PharmacySupplyService {
    private final JdbcTemplate db;
    private final MedHubAuthorization auth;
    private final AuditEventService audit;

    public PharmacySupplyService(JdbcTemplate db, MedHubAuthorization auth, AuditEventService audit) {
        this.db=db; this.auth=auth; this.audit=audit;
    }

    private UUID scope(UUID facility, String permission) {
        UUID tenant=TenantContext.getTenantId();
        if(tenant==null || !auth.hasPermission(facility,permission))
            throw new AccessDeniedException("Permission denied");
        return tenant;
    }

    private UUID actor(UUID tenant) {
        var authentication=SecurityContextHolder.getContext().getAuthentication();
        if(!(authentication instanceof JwtAuthenticationToken jwt) || jwt.getToken().getIssuer()==null)
            throw new AccessDeniedException("Authenticated identity required");
        return db.queryForObject("""
            select u.id from app_users u join tenant_memberships m on m.user_id=u.id
            where m.tenant_id=? and m.membership_status='ACTIVE' and u.status='ACTIVE'
              and u.identity_issuer=? and u.identity_subject=?
            """,UUID.class,tenant,jwt.getToken().getIssuer().toString(),jwt.getToken().getSubject());
    }

    private String required(String value) {
        if(!StringUtils.hasText(value)) throw new IllegalArgumentException("Required value missing");
        return value.trim();
    }

    private BigDecimal nonNegative(BigDecimal value) {
        if(value==null || value.signum()<0 || value.scale()>3 || value.compareTo(new BigDecimal("999999999.999"))>0)
            throw new IllegalArgumentException("Invalid quantity");
        return value;
    }

    private BigDecimal positive(BigDecimal value) {
        if(value==null || value.signum()<=0 || value.scale()>3 || value.compareTo(new BigDecimal("999999999.999"))>0)
            throw new IllegalArgumentException("Invalid quantity");
        return value;
    }

    private LocalDate localDate(Object value) {
        if(value instanceof LocalDate date) return date;
        if(value instanceof java.sql.Date date) return date.toLocalDate();
        throw new IllegalArgumentException("Invalid database date value");
    }
    private String fingerprint(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch(Exception e) { throw new IllegalStateException("Fingerprint unavailable",e); }
    }

    private void event(UUID facility, UUID id, String action) {
        audit.record("pharmacy."+action,"pharmacy_supply",id.toString(),
            AuditEventService.Outcome.SUCCESS,"PHARMACY_SUPPLY",null,facility,Map.of());
    }

    public record PurchaseLine(UUID medicationId, BigDecimal quantity, BigDecimal unitCost) {}
    public record ReceiptLine(UUID purchaseOrderLineId, String lotNumber, LocalDate expiryDate, BigDecimal quantity) {}
    public record StocktakeLine(UUID lotId, BigDecimal countedQuantity) {}

    @Transactional
    public UUID supplier(UUID facility, String code, String name, String phone, String email) {
        UUID tenant=scope(facility,"pharmacy.supply"), user=actor(tenant);
        UUID id=db.queryForObject("""
            insert into pharmacy_suppliers(tenant_id,facility_id,supplier_code,name,phone,email,created_by)
            values(?,?,?,?,?,?,?) returning id
            """,UUID.class,tenant,facility,required(code),required(name),phone,email,user);
        event(facility,id,"supplier.created");
        return id;
    }

    @Transactional(readOnly=true)
    public List<Map<String,Object>> suppliers(UUID facility) {
        UUID tenant=scope(facility,"pharmacy.read");
        return db.queryForList("""
            select id,supplier_code,name,phone,email,active,created_at
            from pharmacy_suppliers where tenant_id=? and facility_id=? order by name,id
            """,tenant,facility);
    }

    @Transactional
    public UUID purchaseOrder(UUID facility, UUID supplierId, String number, List<PurchaseLine> lines) {
        UUID tenant=scope(facility,"pharmacy.supply"), user=actor(tenant);
        if(lines==null || lines.isEmpty() || lines.size()>200) throw new IllegalArgumentException("One to 200 purchase lines are required");
        Integer supplierCount=db.queryForObject("""
            select count(*) from pharmacy_suppliers where tenant_id=? and facility_id=? and id=? and active
            """,Integer.class,tenant,facility,supplierId);
        if(supplierCount==null || supplierCount!=1) throw new IllegalArgumentException("Active supplier required");
        UUID id=db.queryForObject("""
            insert into pharmacy_purchase_orders(tenant_id,facility_id,supplier_id,order_number,created_by)
            values(?,?,?,?,?) returning id
            """,UUID.class,tenant,facility,supplierId,required(number),user);
        Set<UUID> medications=new HashSet<>();
        for(PurchaseLine line:lines) {
            if(line==null || line.medicationId()==null || !medications.add(line.medicationId()))
                throw new IllegalArgumentException("Each medication may appear once per purchase order");
            BigDecimal quantity=positive(line.quantity());
            BigDecimal cost=line.unitCost();
            if(cost==null || cost.signum()<0 || cost.scale()>2) throw new IllegalArgumentException("Invalid unit cost");
            db.update("""
                insert into pharmacy_purchase_order_lines(tenant_id,facility_id,purchase_order_id,medication_id,ordered_quantity,unit_cost)
                select ?,?,?,m.id,?,? from pharmacy_medications m
                where m.tenant_id=? and m.facility_id=? and m.id=? and m.active
                """,tenant,facility,id,quantity,cost,tenant,facility,line.medicationId());
        }
        Integer count=db.queryForObject("select count(*) from pharmacy_purchase_order_lines where tenant_id=? and facility_id=? and purchase_order_id=?",Integer.class,tenant,facility,id);
        if(count==null || count!=lines.size()) throw new IllegalArgumentException("Every purchase line must reference an active facility medication");
        event(facility,id,"purchase_order.created");
        return id;
    }

    @Transactional
    public void approvePurchaseOrder(UUID facility, UUID orderId) {
        UUID tenant=scope(facility,"pharmacy.supply"), user=actor(tenant);
        Map<String,Object> order=db.queryForMap("""
            select status from pharmacy_purchase_orders
            where tenant_id=? and facility_id=? and id=? for update
            """,tenant,facility,orderId);
        if(!"DRAFT".equals(order.get("status"))) throw new IllegalArgumentException("Only draft purchase orders can be approved");
        Integer lines=db.queryForObject("select count(*) from pharmacy_purchase_order_lines where tenant_id=? and facility_id=? and purchase_order_id=?",Integer.class,tenant,facility,orderId);
        if(lines==null || lines==0) throw new IllegalArgumentException("Purchase order must contain lines");
        db.update("""
            update pharmacy_purchase_orders set status='APPROVED',approved_by=?,approved_at=now()
            where tenant_id=? and facility_id=? and id=?
            """,user,tenant,facility,orderId);
        event(facility,orderId,"purchase_order.approved");
    }

    @Transactional
    public UUID receive(UUID facility, UUID orderId, String receiptNumber, String idempotencyKey, List<ReceiptLine> lines) {
        UUID tenant=scope(facility,"pharmacy.receive"), user=actor(tenant);
        if(lines==null || lines.isEmpty() || lines.size()>200) throw new IllegalArgumentException("One to 200 receipt lines are required");
        Set<UUID> receiptLineIds=new HashSet<>();
        Map<String,Object> order=db.queryForMap("""
            select status from pharmacy_purchase_orders
            where tenant_id=? and facility_id=? and id=? for update
            """,tenant,facility,orderId);
        List<String> canonical=new ArrayList<>();
        for(ReceiptLine line:lines) {
            if(line==null || line.purchaseOrderLineId()==null || !receiptLineIds.add(line.purchaseOrderLineId()) || line.expiryDate()==null || line.expiryDate().isBefore(LocalDate.now()))
                throw new IllegalArgumentException("Invalid receipt line");
            canonical.add(line.purchaseOrderLineId()+":"+required(line.lotNumber())+":"+line.expiryDate()+":"+positive(line.quantity()).stripTrailingZeros().toPlainString());
        }
        Collections.sort(canonical);
        String hash=fingerprint(orderId+":"+required(receiptNumber)+":"+String.join("|",canonical));
        String key=required(idempotencyKey);
        db.query("select pg_advisory_xact_lock(hashtextextended(?,0))",rs->null,tenant+":"+facility+":"+key);
        List<Map<String,Object>> prior=db.queryForList("""
            select id,payload_fingerprint from pharmacy_goods_receipts
            where tenant_id=? and facility_id=? and idempotency_key=?
            """,tenant,facility,key);
        if(!prior.isEmpty()) {
            if(!hash.equals(prior.get(0).get("payload_fingerprint"))) throw new IllegalArgumentException("Receipt idempotency key conflict");
            return (UUID)prior.get(0).get("id");
        }
        if(!Set.of("APPROVED","PARTIALLY_RECEIVED").contains(order.get("status")))
            throw new IllegalArgumentException("Approved, not-yet-complete purchase order required");
        UUID receipt=db.queryForObject("""
            insert into pharmacy_goods_receipts(tenant_id,facility_id,purchase_order_id,receipt_number,idempotency_key,payload_fingerprint,received_by)
            values(?,?,?,?,?,?,?) returning id
            """,UUID.class,tenant,facility,orderId,required(receiptNumber),key,hash,user);
        int index=0;
        for(ReceiptLine line:lines) {
            Map<String,Object> poLine=db.queryForMap("""
                select medication_id,ordered_quantity,received_quantity,unit_cost from pharmacy_purchase_order_lines
                where tenant_id=? and facility_id=? and purchase_order_id=? and id=? for update
                """,tenant,facility,orderId,line.purchaseOrderLineId());
            BigDecimal quantity=positive(line.quantity());
            BigDecimal remaining=((BigDecimal)poLine.get("ordered_quantity")).subtract((BigDecimal)poLine.get("received_quantity"));
            if(quantity.compareTo(remaining)>0) throw new IllegalArgumentException("Receipt exceeds outstanding purchase quantity");
            UUID medication=(UUID)poLine.get("medication_id");
            String lotNumber=required(line.lotNumber());
            List<Map<String,Object>> lots=db.queryForList("""
                select id,expiry_date from pharmacy_lots
                where tenant_id=? and facility_id=? and medication_id=? and lot_number=?
                for update
                """,tenant,facility,medication,lotNumber);
            UUID lot;
            if(lots.isEmpty()) {
                lot=db.queryForObject("""
                    insert into pharmacy_lots(tenant_id,facility_id,medication_id,lot_number,expiry_date)
                    values(?,?,?,?,?) returning id
                    """,UUID.class,tenant,facility,medication,lotNumber,line.expiryDate());
            } else {
                lot=(UUID)lots.get(0).get("id");
                if(!line.expiryDate().equals(localDate(lots.get(0).get("expiry_date"))))
                    throw new IllegalArgumentException("Existing lot expiry does not match supplier receipt");
            }
            UUID movement=db.queryForObject("""
                insert into pharmacy_movements(tenant_id,facility_id,lot_id,kind,quantity,unit_cost,cost_currency,reason,idempotency_key,created_by)
                values(?,?,?,'RECEIPT',?,?,'RWF',?,?,?) returning id
                """,UUID.class,tenant,facility,lot,quantity,poLine.get("unit_cost"),"Supplier receipt "+required(receiptNumber),
                "GRN-"+receipt+"-"+(++index),user);
            db.update("""
                insert into pharmacy_goods_receipt_lines(tenant_id,facility_id,receipt_id,purchase_order_line_id,lot_id,quantity,movement_id)
                values(?,?,?,?,?,?,?)
                """,tenant,facility,receipt,line.purchaseOrderLineId(),lot,quantity,movement);
            db.update("""
                update pharmacy_purchase_order_lines set received_quantity=received_quantity+?
                where tenant_id=? and facility_id=? and id=?
                """,quantity,tenant,facility,line.purchaseOrderLineId());
        }
        Integer outstanding=db.queryForObject("""
            select count(*) from pharmacy_purchase_order_lines
            where tenant_id=? and facility_id=? and purchase_order_id=? and received_quantity<ordered_quantity
            """,Integer.class,tenant,facility,orderId);
        db.update("""
            update pharmacy_purchase_orders set status=?
            where tenant_id=? and facility_id=? and id=?
            """,(outstanding!=null && outstanding==0)?"RECEIVED":"PARTIALLY_RECEIVED",tenant,facility,orderId);
        event(facility,receipt,"goods_receipt.posted");
        return receipt;
    }

    @Transactional
    public UUID transfer(UUID sourceFacility, UUID destinationFacility, UUID sourceLot, BigDecimal quantity, String key) {
        UUID tenant=scope(sourceFacility,"pharmacy.transfer");
        if(sourceFacility.equals(destinationFacility)) throw new IllegalArgumentException("Source and destination facilities must differ");
        if(!auth.hasPermission(destinationFacility,"pharmacy.transfer")) throw new AccessDeniedException("Destination facility permission denied");
        UUID user=actor(tenant);
        BigDecimal amount=positive(quantity);
        String facilityPair=sourceFacility.compareTo(destinationFacility)<0?sourceFacility+":"+destinationFacility:destinationFacility+":"+sourceFacility;
        db.query("select pg_advisory_xact_lock(hashtextextended(?,0))",rs->null,tenant+":"+facilityPair);
        String idempotency=required(key);
        List<Map<String,Object>> prior=db.queryForList("""
            select id,destination_facility_id,source_lot_id,quantity from pharmacy_stock_transfers
            where tenant_id=? and source_facility_id=? and idempotency_key=?
            """,tenant,sourceFacility,idempotency);
        if(!prior.isEmpty()) {
            Map<String,Object> row=prior.get(0);
            if(!destinationFacility.equals(row.get("destination_facility_id")) || !sourceLot.equals(row.get("source_lot_id")) || amount.compareTo((BigDecimal)row.get("quantity"))!=0)
                throw new IllegalArgumentException("Transfer idempotency key conflict");
            return (UUID)row.get("id");
        }
        Map<String,Object> source=db.queryForMap("""
            select l.medication_id,l.lot_number,l.expiry_date,l.on_hand_quantity,l.unit_cost,l.cost_currency,m.code,m.strength,m.unit
            from pharmacy_lots l join pharmacy_medications m on m.tenant_id=l.tenant_id and m.facility_id=l.facility_id and m.id=l.medication_id
            where l.tenant_id=? and l.facility_id=? and l.id=? for update of l
            """,tenant,sourceFacility,sourceLot);
        if(((BigDecimal)source.get("on_hand_quantity")).compareTo(amount)<0) throw new IllegalArgumentException("Insufficient stock for transfer");
        if(localDate(source.get("expiry_date")).isBefore(LocalDate.now())) throw new IllegalArgumentException("Expired stock cannot be transferred");
        UUID destinationMedication=db.queryForObject("""
            select id from pharmacy_medications where tenant_id=? and facility_id=? and code=? and strength=? and unit=? and active
            """,UUID.class,tenant,destinationFacility,source.get("code"),source.get("strength"),source.get("unit"));
        List<Map<String,Object>> destLots=db.queryForList("""
            select id,expiry_date from pharmacy_lots where tenant_id=? and facility_id=? and medication_id=? and lot_number=? for update
            """,tenant,destinationFacility,destinationMedication,source.get("lot_number"));
        UUID destinationLot;
        if(destLots.isEmpty()) {
            destinationLot=db.queryForObject("""
                insert into pharmacy_lots(tenant_id,facility_id,medication_id,lot_number,expiry_date)
                values(?,?,?,?,?) returning id
                """,UUID.class,tenant,destinationFacility,destinationMedication,source.get("lot_number"),localDate(source.get("expiry_date")));
        } else {
            destinationLot=(UUID)destLots.get(0).get("id");
            if(!localDate(source.get("expiry_date")).equals(localDate(destLots.get(0).get("expiry_date"))))
                throw new IllegalArgumentException("Destination lot expiry mismatch");
        }
        UUID transfer=UUID.randomUUID();
        UUID sourceMovement=db.queryForObject("""
            insert into pharmacy_movements(tenant_id,facility_id,lot_id,kind,quantity,unit_cost,cost_currency,reason,idempotency_key,created_by)
            values(?,?,?,'ADJUST_OUT',?,?,?, ?,?,?) returning id
            """,UUID.class,tenant,sourceFacility,sourceLot,amount,source.get("unit_cost"),source.get("cost_currency"),
            "Inter-facility transfer "+transfer,"TR-"+transfer+"-OUT",user);
        UUID destinationMovement=db.queryForObject("""
            insert into pharmacy_movements(tenant_id,facility_id,lot_id,kind,quantity,unit_cost,cost_currency,reason,idempotency_key,created_by)
            values(?,?,?,'RECEIPT',?,?,?, ?,?,?) returning id
            """,UUID.class,tenant,destinationFacility,destinationLot,amount,source.get("unit_cost"),source.get("cost_currency"),
            "Inter-facility transfer "+transfer,"TR-"+transfer+"-IN",user);
        db.update("""
            insert into pharmacy_stock_transfers(id,tenant_id,source_facility_id,destination_facility_id,source_lot_id,destination_lot_id,quantity,idempotency_key,created_by,source_movement_id,destination_movement_id)
            values(?,?,?,?,?,?,?,?,?,?,?)
            """,transfer,tenant,sourceFacility,destinationFacility,sourceLot,destinationLot,amount,idempotency,user,sourceMovement,destinationMovement);
        event(sourceFacility,transfer,"stock_transfer.posted");
        return transfer;
    }

    @Transactional
    public UUID stocktake(UUID facility, String reference, String key, List<StocktakeLine> lines) {
        UUID tenant=scope(facility,"pharmacy.stocktake"), user=actor(tenant);
        if(lines==null || lines.isEmpty() || lines.size()>500) throw new IllegalArgumentException("One to 500 stocktake lines are required");
        Set<UUID> seen=new HashSet<>();
        for(StocktakeLine line:lines) if(line==null || line.lotId()==null || !seen.add(line.lotId())) throw new IllegalArgumentException("Duplicate or invalid stocktake lot");
        String canonical=lines.stream().sorted(Comparator.comparing(x->x.lotId().toString()))
            .map(x->x.lotId()+":"+nonNegative(x.countedQuantity()).stripTrailingZeros().toPlainString()).reduce((a,b)->a+"|"+b).orElse("");
        String hash=fingerprint(canonical), idempotency=required(key);
        db.query("select pg_advisory_xact_lock(hashtextextended(?,0))",rs->null,tenant+":"+facility+":"+idempotency);
        List<Map<String,Object>> prior=db.queryForList("""
            select id,reference,payload_fingerprint from pharmacy_stocktakes where tenant_id=? and facility_id=? and idempotency_key=?
            """,tenant,facility,idempotency);
        if(!prior.isEmpty()) {
            if(!reference.equals(prior.get(0).get("reference")) || !hash.equals(prior.get(0).get("payload_fingerprint"))) throw new IllegalArgumentException("Stocktake idempotency key conflict");
            return (UUID)prior.get(0).get("id");
        }
        UUID id=db.queryForObject("""
            insert into pharmacy_stocktakes(tenant_id,facility_id,reference,idempotency_key,payload_fingerprint,created_by)
            values(?,?,?,?,?,?) returning id
            """,UUID.class,tenant,facility,required(reference),idempotency,hash,user);
        List<StocktakeLine> orderedLines=lines.stream().sorted(Comparator.comparing(x->x.lotId().toString())).toList();
        for(StocktakeLine line:orderedLines) {
            Map<String,Object> lot=db.queryForMap("""
                select on_hand_quantity,unit_cost,cost_currency from pharmacy_lots where tenant_id=? and facility_id=? and id=? for update
                """,tenant,facility,line.lotId());
            BigDecimal expected=(BigDecimal)lot.get("on_hand_quantity"), counted=nonNegative(line.countedQuantity());
            UUID movement=null;
            int comparison=counted.compareTo(expected);
            if(comparison!=0) {
                BigDecimal delta=counted.subtract(expected).abs();
                movement=db.queryForObject("""
                    insert into pharmacy_movements(tenant_id,facility_id,lot_id,kind,quantity,unit_cost,cost_currency,reason,idempotency_key,created_by)
                    values(?,?,?,?,?,?,?,?,?,?) returning id
                    """,UUID.class,tenant,facility,line.lotId(),comparison>0?"ADJUST_IN":"ADJUST_OUT",delta,
                    lot.get("unit_cost"),lot.get("cost_currency"),
                    "Physical stocktake "+required(reference),"ST-"+id+"-"+line.lotId(),user);
            }
            db.update("""
                insert into pharmacy_stocktake_lines(tenant_id,facility_id,stocktake_id,lot_id,expected_quantity,counted_quantity,movement_id)
                values(?,?,?,?,?,?,?)
                """,tenant,facility,id,line.lotId(),expected,counted,movement);
        }
        event(facility,id,"stocktake.posted");
        return id;
    }

    @Transactional
    public UUID reconcile(UUID facility) {
        UUID tenant=scope(facility,"pharmacy.reconcile"), user=actor(tenant);
        List<Map<String,Object>> rows=db.queryForList("""
            select l.id as lot_id,l.on_hand_quantity as protected_quantity,
              coalesce(sum(case when m.kind in ('RECEIPT','ADJUST_IN') then m.quantity else -m.quantity end),0) as ledger_quantity
            from pharmacy_lots l left join pharmacy_movements m
              on m.tenant_id=l.tenant_id and m.facility_id=l.facility_id and m.lot_id=l.id
            where l.tenant_id=? and l.facility_id=?
            group by l.id,l.on_hand_quantity order by l.id
            """,tenant,facility);
        long differences=rows.stream().filter(row->((BigDecimal)row.get("protected_quantity")).compareTo((BigDecimal)row.get("ledger_quantity"))!=0).count();
        UUID run=db.queryForObject("""
            insert into pharmacy_reconciliation_runs(tenant_id,facility_id,status,lots_checked,discrepancies,created_by)
            values(?,?,?,?,?,?) returning id
            """,UUID.class,tenant,facility,differences==0?"CLEAN":"DISCREPANCY",rows.size(),differences,user);
        for(Map<String,Object> row:rows) {
            BigDecimal ledger=(BigDecimal)row.get("ledger_quantity"), protectedBalance=(BigDecimal)row.get("protected_quantity");
            db.update("""
                insert into pharmacy_reconciliation_lines(tenant_id,facility_id,run_id,lot_id,ledger_quantity,protected_quantity,difference)
                values(?,?,?,?,?,?,?)
                """,tenant,facility,run,row.get("lot_id"),ledger,protectedBalance,protectedBalance.subtract(ledger));
        }
        event(facility,run,"inventory.reconciled");
        return run;
    }

    @Transactional
    public void setReorderLevel(UUID facility,UUID medication,BigDecimal minimum,int nearExpiryDays) {
        UUID tenant=scope(facility,"pharmacy.alerts"),user=actor(tenant);
        BigDecimal threshold=nonNegative(minimum);
        if(nearExpiryDays<0 || nearExpiryDays>365) throw new IllegalArgumentException("Near-expiry window must be between 0 and 365 days");
        int updated=db.update("""
            insert into pharmacy_reorder_levels(tenant_id,facility_id,medication_id,minimum_on_hand_quantity,near_expiry_days,updated_by)
            select ?,?,m.id,?,?,? from pharmacy_medications m
            where m.tenant_id=? and m.facility_id=? and m.id=? and m.active
            on conflict(tenant_id,facility_id,medication_id) do update
              set minimum_on_hand_quantity=excluded.minimum_on_hand_quantity,near_expiry_days=excluded.near_expiry_days,
                  updated_by=excluded.updated_by,updated_at=now()
            """,tenant,facility,threshold,nearExpiryDays,user,tenant,facility,medication);
        if(updated!=1) throw new IllegalArgumentException("Active facility medication required");
        event(facility,medication,"inventory.alert_threshold.updated");
    }

    @Transactional(readOnly=true)
    public Map<String,Object> valuation(UUID facility) {
        UUID tenant=scope(facility,"pharmacy.read");
        Map<String,Object> summary=db.queryForMap("""
            select coalesce(sum(on_hand_quantity),0) as total_units,
              coalesce(sum(on_hand_quantity) filter(where unit_cost is not null),0) as valued_units,
              coalesce(sum(on_hand_quantity) filter(where unit_cost is null),0) as unvalued_units,
              coalesce(round(sum(on_hand_quantity*unit_cost) filter(where unit_cost is not null),2),0) as valued_inventory_value,
              count(*) filter(where on_hand_quantity>0 and unit_cost is not null) as valued_lots,
              count(*) filter(where on_hand_quantity>0 and unit_cost is null) as unvalued_lots
            from pharmacy_lots where tenant_id=? and facility_id=?
            """,tenant,facility);
        List<Map<String,Object>> lots=db.queryForList("""
            select l.id,l.lot_number,l.expiry_date,l.on_hand_quantity,l.unit_cost,l.cost_currency,
              case when l.unit_cost is null then null else round(l.on_hand_quantity*l.unit_cost,2) end as estimated_value,
              case when l.on_hand_quantity=0 then 'NO_STOCK'
                   when l.unit_cost is null then 'UNVALUED'
                   else 'VALUED' end as valuation_status,
              m.code,m.name,m.strength,m.unit
            from pharmacy_lots l
            join pharmacy_medications m on m.tenant_id=l.tenant_id and m.facility_id=l.facility_id and m.id=l.medication_id
            where l.tenant_id=? and l.facility_id=? and l.on_hand_quantity>0
            order by m.name,l.expiry_date,l.lot_number,l.id
            """,tenant,facility);
        return Map.of("currency","RWF","summary",summary,"lots",lots);
    }

    @Transactional(readOnly=true)
    public List<Map<String,Object>> alerts(UUID facility) {
        UUID tenant=scope(facility,"pharmacy.alerts");
        return db.queryForList("""
            select 'EXPIRED_LOT' as alert_type,l.id as reference_id,m.name,l.lot_number,l.expiry_date,
              l.on_hand_quantity as current_quantity,0::numeric as threshold_quantity
            from pharmacy_lots l join pharmacy_medications m
              on m.tenant_id=l.tenant_id and m.facility_id=l.facility_id and m.id=l.medication_id
            where l.tenant_id=? and l.facility_id=? and l.expiry_date<current_date and l.on_hand_quantity>0
            union all
            select 'NEAR_EXPIRY' as alert_type,l.id as reference_id,m.name,l.lot_number,l.expiry_date,
              l.on_hand_quantity as current_quantity,coalesce(r.near_expiry_days,30)::numeric as threshold_quantity
            from pharmacy_lots l join pharmacy_medications m
              on m.tenant_id=l.tenant_id and m.facility_id=l.facility_id and m.id=l.medication_id
            left join pharmacy_reorder_levels r
              on r.tenant_id=l.tenant_id and r.facility_id=l.facility_id and r.medication_id=l.medication_id
            where l.tenant_id=? and l.facility_id=? and l.expiry_date>=current_date
              and l.expiry_date<=current_date+coalesce(r.near_expiry_days,30) and l.on_hand_quantity>0
            union all
            select 'LOW_STOCK' as alert_type,m.id as reference_id,m.name,null::text as lot_number,null::date as expiry_date,
              coalesce(sum(l.on_hand_quantity) filter(where l.expiry_date>=current_date),0) as current_quantity,
              r.minimum_on_hand_quantity as threshold_quantity
            from pharmacy_reorder_levels r join pharmacy_medications m
              on m.tenant_id=r.tenant_id and m.facility_id=r.facility_id and m.id=r.medication_id
            left join pharmacy_lots l on l.tenant_id=m.tenant_id and l.facility_id=m.facility_id and l.medication_id=m.id
            where r.tenant_id=? and r.facility_id=? and r.minimum_on_hand_quantity>0
            group by m.id,m.name,r.minimum_on_hand_quantity
            having coalesce(sum(l.on_hand_quantity) filter(where l.expiry_date>=current_date),0)<r.minimum_on_hand_quantity
            order by alert_type,expiry_date nulls last,reference_id
            """,tenant,facility,tenant,facility,tenant,facility);
    }
    @Transactional(readOnly=true)
    public List<Map<String,Object>> purchaseOrderLines(UUID facility, UUID orderId) {
        UUID tenant=scope(facility,"pharmacy.read");
        return db.queryForList("""
            select l.id,l.medication_id,m.code,m.name,m.strength,l.ordered_quantity,l.received_quantity,
              (l.ordered_quantity-l.received_quantity) as outstanding_quantity,l.unit_cost,p.status
            from pharmacy_purchase_order_lines l
            join pharmacy_purchase_orders p on p.tenant_id=l.tenant_id and p.facility_id=l.facility_id and p.id=l.purchase_order_id
            join pharmacy_medications m on m.tenant_id=l.tenant_id and m.facility_id=l.facility_id and m.id=l.medication_id
            where l.tenant_id=? and l.facility_id=? and l.purchase_order_id=?
            order by m.name,l.id
            """,tenant,facility,orderId);
    }

    @Transactional(readOnly=true)
    public List<Map<String,Object>> purchaseOrders(UUID facility) {
        UUID tenant=scope(facility,"pharmacy.read");
        return db.queryForList("""
            select p.id,p.order_number,p.status,s.name as supplier_name,p.created_at,p.approved_at,
              count(l.id) as line_count,coalesce(sum(l.ordered_quantity),0) as ordered_units,
              coalesce(sum(l.received_quantity),0) as received_units
            from pharmacy_purchase_orders p join pharmacy_suppliers s
              on s.tenant_id=p.tenant_id and s.facility_id=p.facility_id and s.id=p.supplier_id
            left join pharmacy_purchase_order_lines l
              on l.tenant_id=p.tenant_id and l.facility_id=p.facility_id and l.purchase_order_id=p.id
            where p.tenant_id=? and p.facility_id=?
            group by p.id,s.name order by p.created_at desc,p.id
            """,tenant,facility);
    }
}
