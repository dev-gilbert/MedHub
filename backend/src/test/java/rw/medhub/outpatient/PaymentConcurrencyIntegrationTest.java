package rw.medhub.outpatient;

import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import rw.medhub.platform.audit.AuditEventService;
import rw.medhub.platform.security.MedHubAuthorization;
import rw.medhub.platform.tenant.TenantContext;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.when;

@SpringBootTest
class PaymentConcurrencyIntegrationTest {
    @Autowired JdbcTemplate db;
    @Autowired PlatformTransactionManager manager;
    @Autowired OutpatientWorkflowService outpatient;
    @MockitoBean MedHubAuthorization authorization;
    @MockitoBean AuditEventService audit;

    private record Fixture(UUID tenant, UUID facility, UUID actor, UUID patient, UUID invoice) {}

    @AfterEach void clear() {
        TenantContext.clear();
        SecurityContextHolder.clearContext();
    }

    private void authenticate(UUID actor) {
        Jwt jwt=Jwt.withTokenValue("synthetic-payment-race").header("alg","none")
            .issuer("https://medhub.test").subject(actor.toString()).build();
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt));
    }

    private Fixture fixture() {
        UUID tenant=UUID.randomUUID(),facility=UUID.randomUUID(),actor=UUID.randomUUID(),
            patient=UUID.randomUUID(),invoice=UUID.randomUUID();
        TenantContext.setTenantId(tenant);
        new TransactionTemplate(manager).executeWithoutResult(tx -> {
            db.update("insert into organizations(id,legal_name,display_name,status) values(?,?,?,'ACTIVE')",
                tenant,"Synthetic payment concurrency","Synthetic payment concurrency");
            db.update("insert into facilities(id,tenant_id,code,name,facility_type) values(?,?,?,'Synthetic payment clinic','CLINIC')",
                facility,tenant,"PC-"+tenant.toString().substring(0,8));
            db.update("insert into app_users(id,identity_issuer,identity_subject,status) values(?,'https://medhub.test',?,'ACTIVE')",
                actor,actor.toString());
            db.update("insert into tenant_memberships(tenant_id,user_id,membership_status) values(?,?,'ACTIVE')",tenant,actor);
            db.update("""
                insert into patient_records(id,tenant_id,facility_id,medical_record_number,given_name,family_name,created_by)
                values(?,?,?,?,'Synthetic','Payment patient',?)
                """,patient,tenant,facility,"PC-"+patient.toString().substring(0,12),actor);
            db.update("""
                insert into patient_facility_access(tenant_id,facility_id,patient_id,granted_by,grant_reason)
                values(?,?,?,?,'Synthetic payment concurrency fixture')
                """,tenant,facility,patient,actor);
            db.update("""
                insert into invoices(id,tenant_id,facility_id,patient_id,invoice_number,status,billing_policy,
                    currency,subtotal,tax_total,total,amount_paid,created_by)
                values(?,?,?,?,?,'DRAFT','PREPAID','RWF',100,0,100,0,?)
                """,invoice,tenant,facility,patient,"PC-"+invoice.toString().substring(0,12),actor);
            db.update("""
                insert into invoice_lines(tenant_id,invoice_id,description,quantity,unit_price,line_total)
                values(?,?,'Synthetic concurrency test line',1,100,100)
                """,tenant,invoice);
            db.update("update invoices set status='ISSUED',issued_at=now() where tenant_id=? and facility_id=? and id=?",
                tenant,facility,invoice);
        });
        when(authorization.hasPermission(eq(facility),anyString())).thenReturn(true);
        return new Fixture(tenant,facility,actor,patient,invoice);
    }

    private OutpatientWorkflowService.PaymentResult collect(Fixture f, BigDecimal amount,
                                                             String key, CountDownLatch start) throws Exception {
        TenantContext.setTenantId(f.tenant());
        authenticate(f.actor());
        try {
            start.await();
            return outpatient.collectPayment(f.facility(),f.invoice(),
                new OutpatientWorkflowService.PaymentInput(amount,"RWF","CASH",null,key));
        } finally {
            TenantContext.clear();
            SecurityContextHolder.clearContext();
        }
    }

    @Test void concurrentCapturesCannotOverpayOneInvoice() throws Exception {
        Fixture f=fixture();
        ExecutorService pool=Executors.newFixedThreadPool(2);
        CountDownLatch start=new CountDownLatch(1);
        try {
            Future<OutpatientWorkflowService.PaymentResult> first=pool.submit(
                () -> collect(f,new BigDecimal("70.00"),"race-payment-a",start));
            Future<OutpatientWorkflowService.PaymentResult> second=pool.submit(
                () -> collect(f,new BigDecimal("70.00"),"race-payment-b",start));
            start.countDown();
            int accepted=0;
            for(Future<OutpatientWorkflowService.PaymentResult> future:List.of(first,second)) {
                try { assertNotNull(future.get(20,TimeUnit.SECONDS)); accepted++; }
                catch(ExecutionException failure) {
                    assertTrue(failure.getCause() instanceof IllegalArgumentException,
                        "Unexpected concurrent payment failure: "+failure.getCause());
                }
            }
            assertEquals(1,accepted);
            TenantContext.setTenantId(f.tenant());
            Map<String,Object> state=new TransactionTemplate(manager).execute(tx -> db.queryForMap("""
                select i.amount_paid,i.status,
                  (select count(*) from payments p where p.tenant_id=i.tenant_id and p.invoice_id=i.id) as payments,
                  (select count(*) from payment_receipts r join payments p on p.tenant_id=r.tenant_id and p.id=r.payment_id
                    where p.tenant_id=i.tenant_id and p.invoice_id=i.id) as receipts
                from invoices i where i.tenant_id=? and i.facility_id=? and i.id=?
                """,f.tenant(),f.facility(),f.invoice()));
            assertEquals(new BigDecimal("70.00"),state.get("amount_paid"));
            assertEquals("PARTIALLY_PAID",state.get("status"));
            assertEquals(1L,((Number)state.get("payments")).longValue());
            assertEquals(1L,((Number)state.get("receipts")).longValue());
        } finally {
            TenantContext.clear();
            pool.shutdownNow();
        }
    }

    @Test void concurrentDuplicateCaptureReturnsOneImmutablePaymentAndReceipt() throws Exception {
        Fixture f=fixture();
        ExecutorService pool=Executors.newFixedThreadPool(2);
        CountDownLatch start=new CountDownLatch(1);
        try {
            Future<OutpatientWorkflowService.PaymentResult> first=pool.submit(
                () -> collect(f,new BigDecimal("30.00"),"duplicate-payment-key",start));
            Future<OutpatientWorkflowService.PaymentResult> second=pool.submit(
                () -> collect(f,new BigDecimal("30.00"),"duplicate-payment-key",start));
            start.countDown();
            var a=first.get(20,TimeUnit.SECONDS);
            var b=second.get(20,TimeUnit.SECONDS);
            assertEquals(a.paymentId(),b.paymentId());
            assertEquals(1,((a.replayed()?1:0)+(b.replayed()?1:0)));
            TenantContext.setTenantId(f.tenant());
            Integer payments=new TransactionTemplate(manager).execute(tx -> db.queryForObject(
                "select count(*) from payments where tenant_id=? and facility_id=? and invoice_id=?",
                Integer.class,f.tenant(),f.facility(),f.invoice()));
            Integer receipts=new TransactionTemplate(manager).execute(tx -> db.queryForObject(
                "select count(*) from payment_receipts r join payments p on p.tenant_id=r.tenant_id and p.id=r.payment_id where p.tenant_id=? and p.facility_id=? and p.invoice_id=?",
                Integer.class,f.tenant(),f.facility(),f.invoice()));
            assertEquals(1,payments);
            assertEquals(1,receipts);
        } finally {
            TenantContext.clear();
            pool.shutdownNow();
        }
    }
}
