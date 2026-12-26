package rw.medhub.outpatient;

import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import rw.medhub.platform.tenant.TenantContext;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
class AppointmentConcurrencyIntegrationTest {
    @Autowired JdbcTemplate db;
    @Autowired PlatformTransactionManager manager;

    private record Fixture(UUID tenant, UUID facility, UUID actor, UUID department,
                           UUID schedule, List<UUID> patients, LocalDate visitDate) {}

    @AfterEach void clearTenant() { TenantContext.clear(); }

    private Fixture fixture(String policy, int capacity, int patientCount) {
        UUID tenant=UUID.randomUUID(), facility=UUID.randomUUID(), actor=UUID.randomUUID(),
            department=UUID.randomUUID(), schedule=UUID.randomUUID();
        List<UUID> patients=new ArrayList<>();
        for(int i=0;i<patientCount;i++) patients.add(UUID.randomUUID());
        LocalDate visitDate=LocalDate.now(ZoneId.of("Africa/Kigali")).plusDays(7);
        TenantContext.setTenantId(tenant);
        new TransactionTemplate(manager).executeWithoutResult(tx -> {
            db.update("insert into organizations(id,legal_name,display_name,status) values(?,?,?,'ACTIVE')",
                tenant,"Synthetic appointment concurrency","Synthetic appointment concurrency");
            db.update("insert into facilities(id,tenant_id,code,name,facility_type) values(?,?,?,'Synthetic concurrency clinic','CLINIC')",
                facility,tenant,"AC-"+tenant.toString().substring(0,8));
            db.update("insert into app_users(id,identity_issuer,identity_subject,status) values(?,'https://medhub.test',?,'ACTIVE')",
                actor,actor.toString());
            db.update("insert into departments(id,tenant_id,facility_id,code,name,department_type) values(?,?,?,'GEN','General','CLINICAL')",
                department,tenant,facility);
            for(int i=0;i<patients.size();i++) {
                UUID patient=patients.get(i);
                db.update("""
                    insert into patient_records(id,tenant_id,facility_id,medical_record_number,given_name,family_name,created_by)
                    values(?,?,?,?,'Synthetic','Booking',?)
                    """,patient,tenant,facility,"AC-"+patient.toString().substring(0,12),actor);
                db.update("""
                    insert into patient_facility_access(tenant_id,facility_id,patient_id,granted_by,grant_reason)
                    values(?,?,?,?,'Synthetic appointment concurrency fixture')
                    """,tenant,facility,patient,actor);
            }
            db.update("""
                insert into provider_schedules(id,tenant_id,facility_id,department_id,weekday,starts_at,ends_at,
                    slot_minutes,effective_from,timezone,booking_policy,max_concurrent)
                values(?,?,?,?,?,'08:00','17:00',30,?,'Africa/Kigali',?,?)
                """,schedule,tenant,facility,department,visitDate.getDayOfWeek().getValue()%7,
                visitDate,policy,capacity);
        });
        return new Fixture(tenant,facility,actor,department,schedule,patients,visitDate);
    }

    private boolean attemptBooking(Fixture f, UUID patient, String suffix, CountDownLatch start) throws Exception {
        TenantContext.setTenantId(f.tenant());
        try {
            start.await();
            new TransactionTemplate(manager).executeWithoutResult(tx -> {
                OffsetDateTime begins=f.visitDate().atTime(10,0).atZone(ZoneId.of("Africa/Kigali")).toOffsetDateTime();
                db.update("""
                    insert into appointments(tenant_id,facility_id,patient_id,department_id,schedule_id,
                        appointment_number,appointment_type,status,starts_at,ends_at,created_by)
                    values(?,?,?,?,?,?,'BOOKED','BOOKED',?,?,?)
                    """,f.tenant(),f.facility(),patient,f.department(),f.schedule(),"RACE-"+suffix,
                    begins,begins.plusMinutes(30),f.actor());
            });
            return true;
        } catch (DataAccessException expectedConflict) {
            return false;
        } finally {
            TenantContext.clear();
        }
    }

    private int race(Fixture f) throws Exception {
        ExecutorService pool=Executors.newFixedThreadPool(f.patients().size());
        CountDownLatch start=new CountDownLatch(1);
        try {
            List<Future<Boolean>> attempts=new ArrayList<>();
            for(int i=0;i<f.patients().size();i++) {
                int index=i;
                attempts.add(pool.submit(() -> attemptBooking(f,f.patients().get(index),"T"+index,start)));
            }
            start.countDown();
            int accepted=0;
            for(Future<Boolean> attempt:attempts) if(attempt.get(20,TimeUnit.SECONDS)) accepted++;
            return accepted;
        } finally {
            pool.shutdownNow();
        }
    }

    @Test void exclusiveScheduleAllowsExactlyOneConcurrentReservation() throws Exception {
        Fixture f=fixture("EXCLUSIVE",1,2);
        assertEquals(1,race(f));
        TenantContext.setTenantId(f.tenant());
        try {
            Integer count=new TransactionTemplate(manager).execute(tx -> db.queryForObject(
                "select count(*) from appointments where tenant_id=? and facility_id=? and schedule_id=?",
                Integer.class,f.tenant(),f.facility(),f.schedule()));
            assertEquals(1,count);
        } finally { TenantContext.clear(); }
    }

    @Test void capacityScheduleAllowsExactlyConfiguredConcurrentReservations() throws Exception {
        Fixture f=fixture("CAPACITY",2,3);
        assertEquals(2,race(f));
        TenantContext.setTenantId(f.tenant());
        try {
            Integer count=new TransactionTemplate(manager).execute(tx -> db.queryForObject(
                "select count(*) from appointments where tenant_id=? and facility_id=? and schedule_id=?",
                Integer.class,f.tenant(),f.facility(),f.schedule()));
            assertEquals(2,count);
        } finally { TenantContext.clear(); }
    }
}
