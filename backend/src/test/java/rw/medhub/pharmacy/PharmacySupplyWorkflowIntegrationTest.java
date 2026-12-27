package rw.medhub.pharmacy;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import rw.medhub.platform.audit.AuditEventService;
import rw.medhub.platform.security.MedHubAuthorization;
import rw.medhub.platform.tenant.TenantContext;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.when;

@SpringBootTest
class PharmacySupplyWorkflowIntegrationTest {
    @Autowired JdbcTemplate db;
    @Autowired PlatformTransactionManager manager;
    @Autowired PharmacySupplyService supply;
    @Autowired PharmacyService pharmacy;
    @MockitoBean MedHubAuthorization authorization;
    @MockitoBean AuditEventService audit;

    private record Fixture(UUID tenant,UUID facility,UUID destinationFacility,UUID user,UUID medication) {}

    @AfterEach void clear() {
        TenantContext.clear();
        SecurityContextHolder.clearContext();
    }

    private Fixture fixture() {
        UUID tenant=UUID.randomUUID(),facility=UUID.randomUUID(),destinationFacility=UUID.randomUUID(),user=UUID.randomUUID(),medication=UUID.randomUUID();
        TenantContext.setTenantId(tenant);
        new TransactionTemplate(manager).executeWithoutResult(status->{
            db.update("insert into organizations(id,legal_name,display_name,status) values(?,'Synthetic supply organization','Synthetic supply organization','ACTIVE')",tenant);
            db.update("insert into facilities(id,tenant_id,code,name,facility_type) values(?,?,'SUPPLY-IT','Synthetic supply clinic','CLINIC')",facility,tenant);
            db.update("insert into facilities(id,tenant_id,code,name,facility_type) values(?,?,'SUPPLY-DEST','Synthetic destination clinic','CLINIC')",destinationFacility,tenant);
            db.update("insert into app_users(id,identity_issuer,identity_subject) values(?,'https://medhub.test',?)",user,user.toString());
            db.update("insert into tenant_memberships(tenant_id,user_id,membership_status) values(?,?,'ACTIVE')",tenant,user);
            db.update("""
                insert into pharmacy_medications(id,tenant_id,facility_id,code,name,strength,unit,created_by)
                values(?,?,?,'SYN-SUP-01','Synthetic stock item','1 unit','unit',?)
                """,medication,tenant,facility,user);
            db.update("""
                insert into pharmacy_medications(tenant_id,facility_id,code,name,strength,unit,created_by)
                values(?,?,'SYN-SUP-01','Synthetic stock item','1 unit','unit',?)
                """,tenant,destinationFacility,user);
        });
        when(authorization.hasPermission(eq(facility),anyString())).thenReturn(true);
        when(authorization.hasPermission(eq(destinationFacility),anyString())).thenReturn(true);
        Jwt jwt=Jwt.withTokenValue("synthetic-supply-token").header("alg","none")
            .issuer("https://medhub.test").subject(user.toString()).build();
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt));
        return new Fixture(tenant,facility,destinationFacility,user,medication);
    }

    private void authenticate(Fixture f) {
        TenantContext.setTenantId(f.tenant());
        Jwt jwt=Jwt.withTokenValue("synthetic-supply-"+UUID.randomUUID()).header("alg","none")
            .issuer("https://medhub.test").subject(f.user().toString()).build();
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt));
    }

    private <T> T inTenant(Fixture f,java.util.function.Supplier<T> query) {
        TenantContext.setTenantId(f.tenant());
        return new TransactionTemplate(manager).execute(status->query.get());
    }

    @Test void supplierReceiptStocktakeAndReconciliationAreTraceableAndIdempotent() {
        Fixture f=fixture();
        UUID supplier=supply.supplier(f.facility(),"SYN-SUP","Synthetic supplier",null,null);
        UUID order=supply.purchaseOrder(f.facility(),supplier,"SYN-PO-001",
            List.of(new PharmacySupplyService.PurchaseLine(f.medication(),new BigDecimal("5"),new BigDecimal("2.50"))));
        supply.approvePurchaseOrder(f.facility(),order);
        UUID lineId=inTenant(f,()->db.queryForObject(
            "select id from pharmacy_purchase_order_lines where tenant_id=? and purchase_order_id=?",UUID.class,f.tenant(),order));

        var receiptLine=new PharmacySupplyService.ReceiptLine(lineId,"SYN-LOT-001",LocalDate.now().plusDays(60),new BigDecimal("5"));
        UUID receipt=supply.receive(f.facility(),order,"SYN-GRN-001","receipt-key-001",List.of(receiptLine));
        assertEquals(receipt,supply.receive(f.facility(),order,"SYN-GRN-001","receipt-key-001",List.of(receiptLine)));
        assertThrows(IllegalArgumentException.class,()->supply.receive(f.facility(),order,"SYN-GRN-001","receipt-key-001",
            List.of(new PharmacySupplyService.ReceiptLine(lineId,"SYN-LOT-001",LocalDate.now().plusDays(60),new BigDecimal("4")))));

        UUID lotId=inTenant(f,()->db.queryForObject(
            "select id from pharmacy_lots where tenant_id=? and facility_id=? and lot_number='SYN-LOT-001'",
            UUID.class,f.tenant(),f.facility()));
        assertEquals(new BigDecimal("5.000"),inTenant(f,()->db.queryForObject(
            "select on_hand_quantity from pharmacy_lots where tenant_id=? and id=?",BigDecimal.class,f.tenant(),lotId)));
        var receiptValuation=supply.valuation(f.facility());
        @SuppressWarnings("unchecked") Map<String,Object> receiptSummary=(Map<String,Object>)receiptValuation.get("summary");
        assertEquals(new BigDecimal("12.50"),receiptSummary.get("valued_inventory_value"));
        assertEquals(new BigDecimal("5.000"),receiptSummary.get("valued_units"));
        UUID secondOrder=supply.purchaseOrder(f.facility(),supplier,"SYN-PO-002",
            List.of(new PharmacySupplyService.PurchaseLine(f.medication(),new BigDecimal("5"),new BigDecimal("3.50"))));
        supply.approvePurchaseOrder(f.facility(),secondOrder);
        UUID secondLineId=inTenant(f,()->db.queryForObject(
            "select id from pharmacy_purchase_order_lines where tenant_id=? and purchase_order_id=?",UUID.class,f.tenant(),secondOrder));
        supply.receive(f.facility(),secondOrder,"SYN-GRN-002","receipt-key-002",
            List.of(new PharmacySupplyService.ReceiptLine(secondLineId,"SYN-LOT-001",LocalDate.now().plusDays(60),new BigDecimal("5"))));
        assertEquals(new BigDecimal("3.00"),inTenant(f,()->db.queryForObject(
            "select unit_cost from pharmacy_lots where tenant_id=? and id=?",BigDecimal.class,f.tenant(),lotId)));
        assertEquals(new BigDecimal("30.00"),((Map<String,Object>)supply.valuation(f.facility()).get("summary")).get("valued_inventory_value"));

        UUID stocktake=supply.stocktake(f.facility(),"SYN-ST-001","stocktake-key-001",
            List.of(new PharmacySupplyService.StocktakeLine(lotId,new BigDecimal("4"))));
        assertEquals(stocktake,supply.stocktake(f.facility(),"SYN-ST-001","stocktake-key-001",
            List.of(new PharmacySupplyService.StocktakeLine(lotId,new BigDecimal("4")))));
        assertThrows(IllegalArgumentException.class,()->supply.stocktake(f.facility(),"SYN-ST-001","stocktake-key-001",
            List.of(new PharmacySupplyService.StocktakeLine(lotId,new BigDecimal("3")))));

        UUID reconciliation=supply.reconcile(f.facility());
        assertEquals("CLEAN",inTenant(f,()->db.queryForObject(
            "select status from pharmacy_reconciliation_runs where tenant_id=? and id=?",String.class,f.tenant(),reconciliation)));
        assertEquals(Integer.valueOf(1),inTenant(f,()->db.queryForObject(
            "select count(*) from pharmacy_goods_receipt_lines where tenant_id=? and receipt_id=?",Integer.class,f.tenant(),receipt)));
        assertEquals(new BigDecimal("4.000"),inTenant(f,()->db.queryForObject(
            "select on_hand_quantity from pharmacy_lots where tenant_id=? and id=?",BigDecimal.class,f.tenant(),lotId)));
        var postStocktake=supply.valuation(f.facility());
        @SuppressWarnings("unchecked") Map<String,Object> postStocktakeSummary=(Map<String,Object>)postStocktake.get("summary");
        assertEquals(new BigDecimal("12.00"),postStocktakeSummary.get("valued_inventory_value"));

        supply.transfer(f.facility(),f.destinationFacility(),lotId,BigDecimal.ONE,"valued-transfer-001");
        UUID destinationLot=inTenant(f,()->db.queryForObject(
            "select id from pharmacy_lots where tenant_id=? and facility_id=? and lot_number='SYN-LOT-001'",
            UUID.class,f.tenant(),f.destinationFacility()));
        assertEquals(new BigDecimal("3.00"),inTenant(f,()->db.queryForObject(
            "select unit_cost from pharmacy_lots where tenant_id=? and facility_id=? and id=?",
            BigDecimal.class,f.tenant(),f.destinationFacility(),destinationLot)));
        assertEquals(new BigDecimal("3.00"),((Map<String,Object>)supply.valuation(f.destinationFacility()).get("summary")).get("valued_inventory_value"));
    }
    @Test void interFacilityTransferPostsBothLedgerSidesAndRetriesExactlyOnce() {
        Fixture f=fixture();
        UUID sourceLot=pharmacy.lot(f.facility(),f.medication(),"SYN-TRANSFER-LOT",LocalDate.now().plusDays(45));
        pharmacy.stock(f.facility(),sourceLot,"RECEIPT",new BigDecimal("5"),"Synthetic transfer opening stock","transfer-opening-stock");
        UUID transfer=supply.transfer(f.facility(),f.destinationFacility(),sourceLot,new BigDecimal("3"),"transfer-key-001");
        assertEquals(transfer,supply.transfer(f.facility(),f.destinationFacility(),sourceLot,new BigDecimal("3"),"transfer-key-001"));
        assertThrows(IllegalArgumentException.class,()->supply.transfer(f.facility(),f.destinationFacility(),sourceLot,new BigDecimal("2"),"transfer-key-001"));

        UUID destinationLot=inTenant(f,()->db.queryForObject(
            "select id from pharmacy_lots where tenant_id=? and facility_id=? and lot_number='SYN-TRANSFER-LOT'",
            UUID.class,f.tenant(),f.destinationFacility()));
        assertEquals(new BigDecimal("2.000"),inTenant(f,()->db.queryForObject(
            "select on_hand_quantity from pharmacy_lots where tenant_id=? and facility_id=? and id=?",
            BigDecimal.class,f.tenant(),f.facility(),sourceLot)));
        assertEquals(new BigDecimal("3.000"),inTenant(f,()->db.queryForObject(
            "select on_hand_quantity from pharmacy_lots where tenant_id=? and facility_id=? and id=?",
            BigDecimal.class,f.tenant(),f.destinationFacility(),destinationLot)));
        assertEquals(Integer.valueOf(1),inTenant(f,()->db.queryForObject(
            "select count(*) from pharmacy_stock_transfers where tenant_id=? and id=?",Integer.class,f.tenant(),transfer)));
        assertEquals(Integer.valueOf(2),inTenant(f,()->db.queryForObject(
            "select count(*) from pharmacy_movements where tenant_id=? and reason like ?",
            Integer.class,f.tenant(),"Inter-facility transfer "+transfer)));
        assertEquals(new BigDecimal("2.000"),((Map<String,Object>)supply.valuation(f.facility()).get("summary")).get("unvalued_units"));
        assertEquals(new BigDecimal("3.000"),((Map<String,Object>)supply.valuation(f.destinationFacility()).get("summary")).get("unvalued_units"));
    }

    @Test void lowStockExpiredAndNearExpiryAlertsUseFacilityThresholds() {
        Fixture f=fixture();
        LocalDate today=inTenant(f,()->db.queryForObject("select current_date",LocalDate.class));
        UUID near=pharmacy.lot(f.facility(),f.medication(),"SYN-NEAR-EXPIRY",today.plusDays(10));
        UUID expired=pharmacy.lot(f.facility(),f.medication(),"SYN-EXPIRED",today.minusDays(1));
        pharmacy.stock(f.facility(),near,"RECEIPT",BigDecimal.ONE,"Synthetic near-expiry receipt","near-expiry-receipt");
        pharmacy.stock(f.facility(),expired,"RECEIPT",BigDecimal.ONE,"Synthetic expired receipt","expired-lot-receipt");
        supply.setReorderLevel(f.facility(),f.medication(),new BigDecimal("3"),30);
        var alerts=supply.alerts(f.facility());
        var types=alerts.stream().map(row->row.get("alert_type").toString()).collect(java.util.stream.Collectors.toSet());
        assertTrue(types.contains("LOW_STOCK"));
        assertTrue(types.contains("NEAR_EXPIRY"));
        assertTrue(types.contains("EXPIRED_LOT"));
    }

    @Test void concurrentDuplicateGoodsReceiptIsSerializedAndPostsOnce() throws Exception {
        Fixture f=fixture();
        UUID supplier=supply.supplier(f.facility(),"SYN-RACE-SUP","Synthetic race supplier",null,null);
        UUID order=supply.purchaseOrder(f.facility(),supplier,"SYN-RACE-PO",
            List.of(new PharmacySupplyService.PurchaseLine(f.medication(),new BigDecimal("5"),new BigDecimal("2.00"))));
        supply.approvePurchaseOrder(f.facility(),order);
        UUID lineId=inTenant(f,()->db.queryForObject(
            "select id from pharmacy_purchase_order_lines where tenant_id=? and purchase_order_id=?",
            UUID.class,f.tenant(),order));
        var line=new PharmacySupplyService.ReceiptLine(lineId,"SYN-RACE-LOT",LocalDate.now().plusDays(90),new BigDecimal("5"));
        CountDownLatch start=new CountDownLatch(1);
        ExecutorService pool=Executors.newFixedThreadPool(2);
        try {
            Callable<UUID> task=()->{
                authenticate(f);
                try {
                    start.await();
                    return supply.receive(f.facility(),order,"SYN-RACE-GRN","same-concurrent-receipt-key",List.of(line));
                } finally { TenantContext.clear();SecurityContextHolder.clearContext(); }
            };
            Future<UUID> first=pool.submit(task),second=pool.submit(task);
            start.countDown();
            UUID a=first.get(15,TimeUnit.SECONDS),b=second.get(15,TimeUnit.SECONDS);
            assertEquals(a,b,"The same idempotency key must resolve to one receipt");
            assertEquals(Integer.valueOf(1),inTenant(f,()->db.queryForObject(
                "select count(*) from pharmacy_goods_receipts where tenant_id=? and facility_id=? and idempotency_key=?",
                Integer.class,f.tenant(),f.facility(),"same-concurrent-receipt-key")));
            assertEquals(Integer.valueOf(1),inTenant(f,()->db.queryForObject(
                "select count(*) from pharmacy_goods_receipt_lines where tenant_id=? and receipt_id=?",
                Integer.class,f.tenant(),a)));
            assertEquals(new BigDecimal("5.000"),inTenant(f,()->db.queryForObject(
                "select on_hand_quantity from pharmacy_lots where tenant_id=? and facility_id=? and lot_number='SYN-RACE-LOT'",
                BigDecimal.class,f.tenant(),f.facility())));
            assertEquals(new BigDecimal("2.0000"),inTenant(f,()->db.queryForObject(
                "select unit_cost from pharmacy_lots where tenant_id=? and facility_id=? and lot_number='SYN-RACE-LOT'",
                BigDecimal.class,f.tenant(),f.facility())));
        } finally { pool.shutdownNow(); }
    }

}
