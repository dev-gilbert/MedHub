package rw.medhub.pharmacy;

import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import rw.medhub.platform.security.MedHubAuthorization;
import rw.medhub.platform.tenant.TenantContext;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
class PharmacyAuthorizationIntegrationTest {
 @Autowired JdbcTemplate db;
 @Autowired PlatformTransactionManager manager;
 @Autowired MedHubAuthorization authorization;
 @AfterEach void clear(){TenantContext.clear();SecurityContextHolder.clearContext();}
 @Test void pharmacyPermissionIsLeastPrivilegeAndFacilityScoped(){
  UUID t=UUID.randomUUID(),f=UUID.randomUUID(),other=UUID.randomUUID(),u=UUID.randomUUID(),role=UUID.randomUUID();
  String issuer="https://pharmacy-security.test",subject="pharmacy-user-"+UUID.randomUUID();
  TenantContext.setTenantId(t);TransactionTemplate tx=new TransactionTemplate(manager);
  tx.executeWithoutResult(s->{
   db.update("insert into organizations(id,legal_name,display_name,status) values(?,'Pharmacy auth test','Pharmacy auth test','ACTIVE')",t);
   db.update("insert into facilities(id,tenant_id,code,name,facility_type) values(?,?,'PHARM-A','Pharmacy A','CLINIC'),(?,?,'PHARM-B','Pharmacy B','CLINIC')",f,t,other,t);
   db.update("insert into app_users(id,identity_issuer,identity_subject,status) values(?,?,?,'ACTIVE')",u,issuer,subject);
   db.update("insert into tenant_memberships(tenant_id,user_id,membership_status) values(?,?,'ACTIVE')",t,u);
   UUID membership= db.queryForObject("select id from tenant_memberships where tenant_id=? and user_id=?",UUID.class,t,u);
   db.update("insert into facility_memberships(tenant_id,facility_id,membership_id) values(?,?,?)",t,f,membership);
   db.update("insert into tenant_roles(tenant_id,id,role_key,display_name,scope) values(?,?,'PHARMACY_READ_TEST','Pharmacy read test','FACILITY')",t,role);
   db.update("insert into tenant_role_permissions(tenant_id,role_id,permission_key) values(?,?,'pharmacy.read')",t,role);
   db.update("insert into membership_role_assignments(tenant_id,membership_id,role_id,facility_id) values(?,?,?,?)",t,membership,role,f);
  });
  Jwt jwt=Jwt.withTokenValue("synthetic").header("alg","none").issuer(issuer).subject(subject).build();
  SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt));
  assertTrue(authorization.hasPermission(f,"pharmacy.read"));
  assertFalse(authorization.hasPermission(f,"pharmacy.dispense"));
  assertFalse(authorization.hasPermission(other,"pharmacy.read"));
  assertFalse(authorization.hasPermission(null,"pharmacy.read"));
 }
}
