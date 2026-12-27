package rw.medhub.pharmacy;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;
import java.util.Map;
import java.util.concurrent.*;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.dao.DataAccessException;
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
class PharmacyWorkflowIntegrationTest {
 @Autowired JdbcTemplate db;
 @Autowired PlatformTransactionManager manager;
 @Autowired PharmacyService pharmacy;
 @MockitoBean MedHubAuthorization authorization;
 @MockitoBean AuditEventService audit;
 @AfterEach void clear(){TenantContext.clear();SecurityContextHolder.clearContext();}

 private record Fixture(UUID tenant,UUID facility,UUID prescriber,UUID pharmacist,UUID patient,UUID encounter) {}
 private Fixture fixture(){
  UUID t=UUID.randomUUID(),f=UUID.randomUUID(),p=UUID.randomUUID(),r=UUID.randomUUID(),patient=UUID.randomUUID(),enc=UUID.randomUUID();
  TenantContext.setTenantId(t);
  new TransactionTemplate(manager).executeWithoutResult(s->{
   db.update("insert into organizations(id,legal_name,display_name,status) values(?,'Synthetic test facility','Synthetic test facility','ACTIVE')",t);
   db.update("insert into facilities(id,tenant_id,code,name,facility_type) values(?,?,'PHARM-IT','Synthetic pharmacy clinic','CLINIC')",f,t);
   db.update("insert into app_users(id,identity_issuer,identity_subject) values(?,'https://medhub.test',?)",p,p.toString());
   db.update("insert into app_users(id,identity_issuer,identity_subject) values(?,'https://medhub.test',?)",r,r.toString());
   db.update("insert into tenant_memberships(tenant_id,user_id,membership_status) values(?,?,'ACTIVE'),(?,?,'ACTIVE')",t,p,t,r);
   db.update("insert into patient_records(id,tenant_id,facility_id,medical_record_number,given_name,family_name,created_by) values(?,?,?,'SYNTHETIC-PHARM','Test','Patient',?)",patient,t,f,p);
   db.update("insert into patient_facility_access(tenant_id,facility_id,patient_id,granted_by) values(?,?,?,?)",t,f,patient,p);
   db.update("""
    insert into encounters(id,tenant_id,facility_id,patient_id,encounter_number,encounter_type,status,created_by)
    values(?,?,?,?,'SYNTHETIC-ENC','OUTPATIENT','IN_PROGRESS',?)
    """,enc,t,f,patient,p);
  });
  when(authorization.hasPermission(eq(f),anyString())).thenReturn(true);
  return new Fixture(t,f,p,r,patient,enc);
 }
 private void authenticate(UUID user){
  Jwt jwt=Jwt.withTokenValue("synthetic-token").header("alg","none")
   .issuer("https://medhub.test").subject(user.toString()).build();
  SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt));
 }
 private UUID prescribe(Fixture x,UUID medication,BigDecimal quantity,String instructions){
  return pharmacy.prescribe(x.facility(),x.encounter(),x.patient(),medication,quantity,
   "1 tablet","ORAL","once daily","5 days",instructions);
 }
 @Test void prescriptionCanBeReviewedAndDispensedExactlyOnce(){
  Fixture x=fixture(); authenticate(x.prescriber());
  UUID med=pharmacy.medication(x.facility(),"SYN-001","Synthetic medication","10 mg","tablet");
  UUID lot=pharmacy.lot(x.facility(),med,"SYN-LOT-1",LocalDate.now().plusDays(20));
  UUID receipt=pharmacy.stock(x.facility(),lot,"RECEIPT",new BigDecimal("5"),"Synthetic opening stock","receipt-e2e");
  assertEquals(receipt,pharmacy.stock(x.facility(),lot,"RECEIPT",new BigDecimal("5"),"Synthetic opening stock","receipt-e2e"));
  assertThrows(IllegalArgumentException.class,()->pharmacy.stock(x.facility(),lot,"RECEIPT",new BigDecimal("6"),"Synthetic opening stock","receipt-e2e"));
  UUID rx=prescribe(x,med,new BigDecimal("4"),"Synthetic test dose");
  Map<String,Object> signed=new TransactionTemplate(manager).execute(tx->db.queryForMap(
   "select dose_instruction,route_code,frequency_instruction,duration_instruction,signed_by,signed_at from pharmacy_prescriptions where tenant_id=? and id=?",
   x.tenant(),rx));
  assertEquals("1 tablet",signed.get("dose_instruction"));
  assertEquals("ORAL",signed.get("route_code"));
  assertEquals("once daily",signed.get("frequency_instruction"));
  assertEquals("5 days",signed.get("duration_instruction"));
  assertEquals(x.prescriber(),signed.get("signed_by"));
  assertNotNull(signed.get("signed_at"));
  assertThrows(DataAccessException.class,()->new TransactionTemplate(manager).execute(tx->db.update("update pharmacy_prescriptions set quantity=99 where tenant_id=? and id=?",x.tenant(),rx)));
  assertThrows(DataAccessException.class,()->new TransactionTemplate(manager).execute(tx->db.update("update pharmacy_prescriptions set route_code='INTRAVENOUS' where tenant_id=? and id=?",x.tenant(),rx)));
  assertThrows(DataAccessException.class,()->new TransactionTemplate(manager).execute(tx->db.update("update pharmacy_prescriptions set status='DISPENSED' where tenant_id=? and id=?",x.tenant(),rx)));
  authenticate(x.pharmacist());
  pharmacy.review(x.facility(),rx,true,"Synthetic independent review");
  UUID firstMovement=pharmacy.dispense(x.facility(),rx,lot,"dispense-e2e",new BigDecimal("1"));
  assertEquals(firstMovement,pharmacy.dispense(x.facility(),rx,lot,"dispense-e2e",new BigDecimal("1")));
  UUID held=pharmacy.recordAdministration(x.facility(),firstMovement,
   new PharmacyService.AdministrationInput("HELD",BigDecimal.ZERO,null,"Synthetic clinical hold","mar-held-1"));
  assertNotNull(held);
  assertThrows(IllegalArgumentException.class,()->pharmacy.recordAdministration(x.facility(),firstMovement,
   new PharmacyService.AdministrationInput("ADMINISTERED",new BigDecimal("0.5"),"INTRAVENOUS","Wrong route","mar-wrong-route")));
  UUID administered=pharmacy.recordAdministration(x.facility(),firstMovement,
   new PharmacyService.AdministrationInput("ADMINISTERED",new BigDecimal("0.5"),"ORAL","Synthetic administration","mar-admin-1"));
  assertEquals(administered,pharmacy.recordAdministration(x.facility(),firstMovement,
   new PharmacyService.AdministrationInput("ADMINISTERED",new BigDecimal("0.5"),"ORAL","Synthetic administration","mar-admin-1")));
  assertThrows(DataAccessException.class,()->new TransactionTemplate(manager).execute(tx->db.update(
   "update pharmacy_administration_events set administered_quantity=1 where tenant_id=? and id=?",x.tenant(),administered)));
  assertThrows(DataAccessException.class,()->new TransactionTemplate(manager).execute(tx->db.update(
   "delete from pharmacy_administration_events where tenant_id=? and id=?",x.tenant(),administered)));
  assertEquals("PARTIALLY_DISPENSED",new TransactionTemplate(manager).execute(tx->db.queryForObject("select status from pharmacy_prescriptions where tenant_id=? and id=?",String.class,x.tenant(),rx)));
  assertEquals(new BigDecimal("1.000"),new TransactionTemplate(manager).execute(tx->db.queryForObject("select dispensed_quantity from pharmacy_prescriptions where tenant_id=? and id=?",BigDecimal.class,x.tenant(),rx)));
  UUID secondMovement=pharmacy.dispense(x.facility(),rx,lot,"dispense-e2e-2",new BigDecimal("2"));
  UUID finalMovement=pharmacy.dispense(x.facility(),rx,lot,"dispense-e2e-3");
  assertThrows(IllegalArgumentException.class,()->pharmacy.returnDispense(x.facility(),firstMovement,new BigDecimal("0.5"),"Synthetic unused medication return",false,"return-unconfirmed"));
  UUID returned=pharmacy.returnDispense(x.facility(),firstMovement,new BigDecimal("0.5"),"Synthetic unused medication return",true,"return-e2e-1");
  assertEquals(returned,pharmacy.returnDispense(x.facility(),firstMovement,new BigDecimal("0.5"),"Synthetic unused medication return",true,"return-e2e-1"));
  assertThrows(IllegalArgumentException.class,()->pharmacy.returnDispense(x.facility(),firstMovement,new BigDecimal("0.6"),"Excess return",true,"return-e2e-2"));
  assertThrows(IllegalArgumentException.class,()->pharmacy.recordAdministration(x.facility(),firstMovement,
   new PharmacyService.AdministrationInput("ADMINISTERED",new BigDecimal("0.1"),"ORAL","Excess administration","mar-excess")));

  assertNotNull(secondMovement);assertNotNull(finalMovement);
  assertEquals(finalMovement,pharmacy.dispense(x.facility(),rx,lot,"dispense-e2e-3"));
  assertThrows(IllegalArgumentException.class,()->pharmacy.dispense(x.facility(),rx,lot,"different-idempotency-key"));
  assertEquals("DISPENSED",new TransactionTemplate(manager).execute(tx->db.queryForObject("select status from pharmacy_prescriptions where tenant_id=? and id=?",String.class,x.tenant(),rx)));
  var history=pharmacy.medicationHistory(x.facility(),x.patient());
  assertEquals(1,history.size());
  assertEquals("ORAL",history.get(0).get("route_code"));
  assertEquals(new BigDecimal("4.000"),history.get(0).get("ledger_dispensed_quantity"));
  assertEquals(new BigDecimal("0.500"),history.get(0).get("returned_quantity"));
  assertEquals(new BigDecimal("0.500"),history.get(0).get("administered_quantity"));
  assertEquals(2,pharmacy.administrationHistory(x.facility(),x.patient()).size());
  assertEquals(2,pharmacy.administrationWorklist(x.facility()).size());
  assertEquals(Integer.valueOf(3),new TransactionTemplate(manager).execute(tx->db.queryForObject("select count(*) from pharmacy_movements where tenant_id=? and prescription_id=? and kind='DISPENSE'",Integer.class,x.tenant(),rx)));
  assertEquals(new BigDecimal("1.000"),new TransactionTemplate(manager).execute(tx->db.queryForObject("select on_hand_quantity from pharmacy_lots where tenant_id=? and id=?",BigDecimal.class,x.tenant(),lot)));
  assertEquals("QUARANTINED",new TransactionTemplate(manager).execute(tx->db.queryForObject(
   "select disposition from pharmacy_dispense_returns where tenant_id=? and id=?",String.class,x.tenant(),returned)));
 }
 @Test void prescriberCannotReviewOwnPrescription(){
  Fixture x=fixture();authenticate(x.prescriber());
  UUID med=pharmacy.medication(x.facility(),"SYN-002","Synthetic medication","5 mg","tablet");
  UUID rx=prescribe(x,med,BigDecimal.ONE,"Synthetic test");
  assertThrows(org.springframework.security.access.AccessDeniedException.class,
   ()->pharmacy.review(x.facility(),rx,true,"Self review"));
 }
 @Test void expiryBoundaryAllowsTodayButRejectsYesterday(){
  Fixture x=fixture();authenticate(x.prescriber());
  UUID med=pharmacy.medication(x.facility(),"SYN-003","Synthetic medication","1 mg","tablet");
  LocalDate databaseToday=db.queryForObject("select current_date",LocalDate.class);
  UUID expired=pharmacy.lot(x.facility(),med,"EXPIRED",databaseToday.minusDays(1));
  UUID today=pharmacy.lot(x.facility(),med,"EXPIRES-TODAY",databaseToday);
  pharmacy.stock(x.facility(),expired,"RECEIPT",BigDecimal.ONE,"Synthetic receipt","expired-receipt");
  pharmacy.stock(x.facility(),today,"RECEIPT",BigDecimal.ONE,"Synthetic receipt","today-receipt");
  UUID rxExpired=prescribe(x,med,BigDecimal.ONE,"Synthetic test");
  UUID rxToday=prescribe(x,med,BigDecimal.ONE,"Synthetic test");
  authenticate(x.pharmacist());
  pharmacy.review(x.facility(),rxExpired,true,"Review");
  pharmacy.review(x.facility(),rxToday,true,"Review");
  assertThrows(IllegalArgumentException.class,()->pharmacy.dispense(x.facility(),rxExpired,expired,"expired-dispense"));
  assertDoesNotThrow(()->pharmacy.dispense(x.facility(),rxToday,today,"today-dispense"));
 }
 @Test void concurrentDispensingCannotOversellOneLot(){
  Fixture x=fixture();authenticate(x.prescriber());
  UUID med=pharmacy.medication(x.facility(),"SYN-004","Synthetic medication","2 mg","tablet");
  LocalDate databaseToday=db.queryForObject("select current_date",LocalDate.class);
  UUID lot=pharmacy.lot(x.facility(),med,"RACE-LOT",databaseToday.plusDays(10));
  pharmacy.stock(x.facility(),lot,"RECEIPT",new BigDecimal("10"),"Synthetic opening stock","race-receipt");
  UUID first=prescribe(x,med,new BigDecimal("7"),"Synthetic order one");
  UUID second=prescribe(x,med,new BigDecimal("7"),"Synthetic order two");
  authenticate(x.pharmacist());pharmacy.review(x.facility(),first,true,"Independent review one");
  pharmacy.review(x.facility(),second,true,"Independent review two");
  ExecutorService pool=Executors.newFixedThreadPool(2);CountDownLatch start=new CountDownLatch(1);
  try{
   Callable<Boolean> one=()->{TenantContext.setTenantId(x.tenant());authenticate(x.pharmacist());try{start.await();pharmacy.dispense(x.facility(),first,lot,"race-first");return true;}catch(IllegalArgumentException e){return false;}finally{TenantContext.clear();SecurityContextHolder.clearContext();}};
   Callable<Boolean> two=()->{TenantContext.setTenantId(x.tenant());authenticate(x.pharmacist());try{start.await();pharmacy.dispense(x.facility(),second,lot,"race-second");return true;}catch(IllegalArgumentException e){return false;}finally{TenantContext.clear();SecurityContextHolder.clearContext();}};
   Future<Boolean> a=pool.submit(one),b=pool.submit(two);start.countDown();
   int successes=(a.get(15,TimeUnit.SECONDS)?1:0)+(b.get(15,TimeUnit.SECONDS)?1:0);
   assertEquals(1,successes);
   assertEquals(new BigDecimal("3.000"),new TransactionTemplate(manager).execute(tx->db.queryForObject("select on_hand_quantity from pharmacy_lots where tenant_id=? and id=?",BigDecimal.class,x.tenant(),lot)));
   assertEquals(Integer.valueOf(1),new TransactionTemplate(manager).execute(tx->db.queryForObject("select count(*) from pharmacy_movements where tenant_id=? and lot_id=? and kind='DISPENSE'",Integer.class,x.tenant(),lot)));
  }catch(Exception e){throw new AssertionError("Concurrent dispensing test failed",e);}
  finally{pool.shutdownNow();}
 }
 @Test void concurrentPartialDispensingCannotExceedOutstandingPrescriptionQuantity() throws Exception {
  Fixture x=fixture();authenticate(x.prescriber());
  UUID med=pharmacy.medication(x.facility(),"SYN-005","Synthetic medication","3 mg","tablet");
  LocalDate databaseToday=new TransactionTemplate(manager).execute(tx->db.queryForObject("select current_date",LocalDate.class));
  UUID lot=pharmacy.lot(x.facility(),med,"PARTIAL-RACE-LOT",databaseToday.plusDays(12));
  pharmacy.stock(x.facility(),lot,"RECEIPT",new BigDecimal("4"),"Synthetic opening stock","partial-race-receipt");
  UUID rx=prescribe(x,med,new BigDecimal("4"),"Synthetic partial order");
  authenticate(x.pharmacist());pharmacy.review(x.facility(),rx,true,"Independent review");
  ExecutorService pool=Executors.newFixedThreadPool(2);CountDownLatch start=new CountDownLatch(1);
  try {
   Callable<Boolean> dispense=()->{TenantContext.setTenantId(x.tenant());authenticate(x.pharmacist());try{start.await();pharmacy.dispense(x.facility(),rx,lot,UUID.randomUUID().toString(),new BigDecimal("3"));return true;}catch(IllegalArgumentException expected){return false;}finally{TenantContext.clear();SecurityContextHolder.clearContext();}};
   Future<Boolean> a=pool.submit(dispense),b=pool.submit(dispense);start.countDown();
   int success=(a.get(15,TimeUnit.SECONDS)?1:0)+(b.get(15,TimeUnit.SECONDS)?1:0);
   assertEquals(1,success);
   assertEquals("PARTIALLY_DISPENSED",new TransactionTemplate(manager).execute(tx->db.queryForObject("select status from pharmacy_prescriptions where tenant_id=? and id=?",String.class,x.tenant(),rx)));
   assertEquals(new BigDecimal("3.000"),new TransactionTemplate(manager).execute(tx->db.queryForObject("select dispensed_quantity from pharmacy_prescriptions where tenant_id=? and id=?",BigDecimal.class,x.tenant(),rx)));
   assertEquals(new BigDecimal("1.000"),new TransactionTemplate(manager).execute(tx->db.queryForObject("select on_hand_quantity from pharmacy_lots where tenant_id=? and id=?",BigDecimal.class,x.tenant(),lot)));
  } finally {pool.shutdownNow();}
 }
 @Test void unfilledPrescriptionCanBeCancelledButPartiallyDispensedCannot() {
  Fixture x=fixture();authenticate(x.prescriber());
  UUID med=pharmacy.medication(x.facility(),"SYN-006","Synthetic medication","4 mg","tablet");
  UUID pending=prescribe(x,med,BigDecimal.ONE,"Synthetic cancellation test");
  pharmacy.cancelPrescription(x.facility(),pending,"Synthetic duplicate order");
  assertEquals("CANCELLED",new TransactionTemplate(manager).execute(tx->db.queryForObject("select status from pharmacy_prescriptions where tenant_id=? and id=?",String.class,x.tenant(),pending)));
  UUID lot=pharmacy.lot(x.facility(),med,"CANCEL-PARTIAL-LOT",LocalDate.now().plusDays(30));
  pharmacy.stock(x.facility(),lot,"RECEIPT",new BigDecimal("3"),"Synthetic opening stock","cancel-partial-receipt");
  UUID partial=prescribe(x,med,new BigDecimal("2"),"Synthetic partial order");
  authenticate(x.pharmacist());pharmacy.review(x.facility(),partial,true,"Independent review");
  pharmacy.dispense(x.facility(),partial,lot,"cancel-partial-dispense",BigDecimal.ONE);
  assertThrows(IllegalArgumentException.class,()->pharmacy.cancelPrescription(x.facility(),partial,"Cannot cancel a partially dispensed prescription"));
 }

 @Test void medicationSubstitutionRequiresOriginalPrescriberApprovalAndLocksDispensingToAlternative() {
  Fixture x=fixture();
  authenticate(x.prescriber());
  UUID originalMed=pharmacy.medication(x.facility(),"SYN-ORIGINAL","Synthetic original medicine","10 mg","tablet");
  UUID originalLot=pharmacy.lot(x.facility(),originalMed,"SYN-ORIGINAL-LOT",LocalDate.now().plusDays(30));
  pharmacy.stock(x.facility(),originalLot,"RECEIPT",new BigDecimal("2"),"Synthetic original stock","sub-original-stock");
  UUID rx=prescribe(x,originalMed,new BigDecimal("2"),"Synthetic substitution directions");
  authenticate(x.pharmacist());
  pharmacy.review(x.facility(),rx,true,"Synthetic independent review");

  UUID substitute=pharmacy.medication(x.facility(),"SYN-SUB-01","Synthetic approved substitute","250 mg","tablet");
  UUID substituteLot=pharmacy.lot(x.facility(),substitute,"SYN-SUB-LOT",LocalDate.now().plusDays(30));
  pharmacy.stock(x.facility(),substituteLot,"RECEIPT",new BigDecimal("2"),"Synthetic substitute opening stock","sub-stock-001");
  UUID request=pharmacy.requestSubstitution(x.facility(),rx,substitute,
      "Original medicine unavailable; prescriber review required","sub-request-001");
  assertThrows(IllegalArgumentException.class,()->pharmacy.dispense(x.facility(),rx,substituteLot,"sub-before-approval",BigDecimal.ONE));
  assertThrows(org.springframework.security.access.AccessDeniedException.class,
      ()->pharmacy.decideSubstitution(x.facility(),request,"APPROVE","Pharmacist cannot approve own substitution"));

  authenticate(x.prescriber());
  pharmacy.decideSubstitution(x.facility(),request,"APPROVE","Prescriber approves this synthetic alternative");
  authenticate(x.pharmacist());
  UUID first=pharmacy.dispense(x.facility(),rx,substituteLot,"sub-dispense-001",BigDecimal.ONE);
  assertNotNull(first);
  assertThrows(IllegalArgumentException.class,()->pharmacy.dispense(x.facility(),rx,originalLot,"sub-original-after-approval",BigDecimal.ONE));
  UUID second=pharmacy.dispense(x.facility(),rx,substituteLot,"sub-dispense-002",BigDecimal.ONE);
  assertNotNull(second);
  Map<String,Object> decision=new TransactionTemplate(manager).execute(tx->db.queryForMap(
      "select status,requested_by,decided_by,dispensed_by from pharmacy_substitution_requests where tenant_id=? and id=?",
      x.tenant(),request));
  assertEquals("DISPENSED",decision.get("status"));
  assertEquals(x.prescriber(),decision.get("decided_by"));
  assertEquals(x.pharmacist(),decision.get("dispensed_by"));
  assertEquals(originalMed,new TransactionTemplate(manager).execute(tx->db.queryForObject(
      "select medication_id from pharmacy_prescriptions where tenant_id=? and id=?",UUID.class,x.tenant(),rx)));
  assertEquals(Integer.valueOf(0),new TransactionTemplate(manager).execute(tx->db.queryForObject(
      "select count(*) from pharmacy_movements where tenant_id=? and prescription_id=? and kind='DISPENSE' and lot_id=?",
      Integer.class,x.tenant(),rx,originalLot)));
 }

 @Test void allergyFormularyInteractionAndDoseRulesBlockUnsafePrescriptions() {
  Fixture x=fixture(); authenticate(x.prescriber());
  UUID medA=pharmacy.medication(x.facility(),"SYN-SAFE-A","Synthetic medicine A","10 mg","tablet");
  UUID medB=pharmacy.medication(x.facility(),"SYN-SAFE-B","Synthetic medicine B","5 mg","tablet");
  UUID medC=pharmacy.medication(x.facility(),"SYN-SAFE-C","Synthetic medicine C","20 mg","tablet");

  UUID allergy=pharmacy.recordMedicationAllergy(x.facility(),x.patient(),medA,
    "SYN-ALLERGEN-A","Synthetic medicine A","Synthetic rash","SEVERE");
  assertThrows(IllegalArgumentException.class,()->prescribe(x,medA,BigDecimal.ONE,"Blocked by allergy"));
  authenticate(x.pharmacist());
  pharmacy.resolveMedicationAllergy(x.facility(),allergy,"Synthetic allergy record reviewed and resolved");

  authenticate(x.prescriber());
  UUID doseRule=pharmacy.createDoseLimit(x.facility(),medA,"mg",new BigDecimal("2"),new BigDecimal("5"),
    "Synthetic maximum single and daily dose");
  authenticate(x.pharmacist());
  pharmacy.approveDoseLimit(x.facility(),doseRule,"Independent synthetic pharmacist approval");
  authenticate(x.prescriber());
  assertThrows(IllegalArgumentException.class,()->prescribe(x,medA,BigDecimal.ONE,"Missing structured dose"));
  UUID safePrescription=pharmacy.prescribe(x.facility(),x.encounter(),x.patient(),medA,BigDecimal.ONE,
    "2 mg","ORAL","twice daily","5 days","Synthetic governed dose",
    new BigDecimal("2"),"mg",new BigDecimal("2"),5);
  assertNotNull(safePrescription);
  assertThrows(IllegalArgumentException.class,()->pharmacy.prescribe(x.facility(),x.encounter(),x.patient(),medA,
    BigDecimal.ONE,"3 mg","ORAL","twice daily","5 days","Synthetic excessive dose",
    new BigDecimal("3"),"mg",new BigDecimal("2"),5));

  UUID existing=prescribe(x,medB,BigDecimal.ONE,"Synthetic interacting medication");
  assertNotNull(existing);
  UUID interaction=pharmacy.createInteractionRule(x.facility(),medA,medB,"MAJOR","BLOCK",
    "Synthetic clinically governed interaction");
  authenticate(x.pharmacist());
  pharmacy.approveInteractionRule(x.facility(),interaction,"Independent synthetic interaction approval");
  authenticate(x.prescriber());
  assertThrows(IllegalArgumentException.class,()->pharmacy.prescribe(x.facility(),x.encounter(),x.patient(),medA,
    BigDecimal.ONE,"1 mg","ORAL","once daily","1 day","Synthetic interaction block",
    BigDecimal.ONE,"mg",BigDecimal.ONE,1));

  UUID formulary=pharmacy.createFormularyRule(x.facility(),medC,"EXCLUDED","Synthetic formulary exclusion");
  authenticate(x.pharmacist());
  pharmacy.approveFormularyRule(x.facility(),formulary,"Independent synthetic formulary approval");
  authenticate(x.prescriber());
  assertThrows(IllegalArgumentException.class,()->prescribe(x,medC,BigDecimal.ONE,"Synthetic formulary block"));
 }

 @Test void returnedStockCanOnlyBeRestockedUnderApprovedFacilityPolicyAndIndependentAttestation() {
  Fixture x=fixture(); authenticate(x.prescriber());
  UUID med=pharmacy.medication(x.facility(),"SYN-RETURN-001","Synthetic return medication","10 mg","tablet");
  UUID lot=pharmacy.lot(x.facility(),med,"SYN-RETURN-LOT",LocalDate.now().plusDays(30));
  pharmacy.stock(x.facility(),lot,"RECEIPT",new BigDecimal("2"),"Synthetic opening stock","return-policy-receipt");
  UUID rx=prescribe(x,med,BigDecimal.ONE,"Synthetic returned stock test");
  authenticate(x.pharmacist());
  pharmacy.review(x.facility(),rx,true,"Synthetic independent prescription review");
  UUID movement=pharmacy.dispense(x.facility(),rx,lot,"return-policy-dispense");

  authenticate(x.prescriber());
  UUID policy=pharmacy.createReturnPolicy(x.facility(),true,true);
  authenticate(x.pharmacist());
  pharmacy.approveReturnPolicy(x.facility(),policy,"Independent sealed return policy approval");

  authenticate(x.prescriber());
  assertThrows(IllegalArgumentException.class,()->pharmacy.returnDispense(x.facility(),movement,BigDecimal.ONE,
    "Synthetic unopened return without integrity",true,"SEALED_UNOPENED",false,true,
    "Synthetic pharmacist restock attestation","return-no-integrity"));
  assertThrows(IllegalArgumentException.class,()->pharmacy.returnDispense(x.facility(),movement,BigDecimal.ONE,
    "Synthetic opened return",true,"OPENED",true,true,
    "Synthetic pharmacist restock attestation","return-opened"));
  UUID returned=pharmacy.returnDispense(x.facility(),movement,BigDecimal.ONE,
    "Synthetic sealed return",true,"SEALED_UNOPENED",true,true,
    "Synthetic independent pharmacist restock attestation","return-restocked");
  assertEquals("RESTOCKED",new TransactionTemplate(manager).execute(tx->db.queryForObject(
    "select disposition from pharmacy_dispense_returns where tenant_id=? and id=?",String.class,x.tenant(),returned)));
  assertEquals(new BigDecimal("2.000"),new TransactionTemplate(manager).execute(tx->db.queryForObject(
    "select on_hand_quantity from pharmacy_lots where tenant_id=? and id=?",BigDecimal.class,x.tenant(),lot)));
 }

}
