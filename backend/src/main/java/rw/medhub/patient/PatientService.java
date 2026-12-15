package rw.medhub.patient;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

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

@Service
public class PatientService {
    private final JdbcTemplate jdbc;
    private final MedHubAuthorization authorization;
    private final AuditEventService audit;

    public PatientService(JdbcTemplate jdbc, MedHubAuthorization authorization, AuditEventService audit) {
        this.jdbc = jdbc;
        this.authorization = authorization;
        this.audit = audit;
    }

    @Transactional
    public List<PatientSummary> search(UUID facilityId, String query) {
        require(facilityId, "patient.read");
        if (!StringUtils.hasText(query) || query.trim().length() < 2) {
            throw new IllegalArgumentException("Search must contain at least two characters");
        }
        String term = query.trim();
        List<PatientSummary> results = jdbc.query("""
            select distinct p.id,p.medical_record_number,p.given_name,p.middle_name,p.family_name,
                   p.date_of_birth,p.phone,p.record_status
              from patient_records p
              join patient_facility_access access
                on access.tenant_id=p.tenant_id and access.patient_id=p.id
               and access.facility_id=? and access.access_status='ACTIVE'
              left join patient_identifiers i
                on i.tenant_id=p.tenant_id and i.patient_id=p.id
             where p.tenant_id=? and p.record_status='ACTIVE'
               and (
                 p.medical_record_number ilike ? or p.given_name ilike ? or p.middle_name ilike ?
                 or p.family_name ilike ? or concat_ws(' ',p.given_name,p.middle_name,p.family_name) ilike ?
                 or p.phone ilike ? or i.normalized_value ilike ?
               )
             order by p.family_name,p.given_name
             limit 50
            """, (rs, n) -> new PatientSummary(
                rs.getObject("id", UUID.class), rs.getString("medical_record_number"),
                rs.getString("given_name"), rs.getString("middle_name"), rs.getString("family_name"),
                rs.getObject("date_of_birth", LocalDate.class), rs.getString("phone"), rs.getString("record_status")),
            tenant(), facilityId, "%" + term + "%", "%" + term + "%", "%" + term + "%",
            "%" + term + "%", "%" + term + "%", "%" + term + "%", "%" + term.toLowerCase(java.util.Locale.ROOT) + "%");
        audit.record("patient.search", "patient_search", facilityId.toString(),
            AuditEventService.Outcome.SUCCESS, null, null, facilityId, Map.of("result_count", results.size()));
        return results;
    }

    @Transactional
    public PatientSummary register(UUID facilityId, RegisterPatient input) {
        require(facilityId, "patient.register");
        UUID tenant = tenant();
        if (input.dateOfBirth() != null && input.dateOfBirth().isAfter(LocalDate.now())) {
            throw new IllegalArgumentException("Date of birth cannot be in the future");
        }
        String given = input.givenName().trim();
        String family = input.familyName().trim();
        String phone = clean(input.phone());

        List<PatientSummary> possible = jdbc.query("""
            select p.id,p.medical_record_number,p.given_name,p.middle_name,p.family_name,p.date_of_birth,p.phone,p.record_status
              from patient_records p
              join patient_facility_access access
                on access.tenant_id=p.tenant_id and access.patient_id=p.id
               and access.facility_id=? and access.access_status='ACTIVE'
             where p.tenant_id=? and p.record_status='ACTIVE'
               and (
                 (? is not null and p.date_of_birth=? and lower(p.given_name)=lower(?) and lower(p.family_name)=lower(?))
                 or (? is not null and p.phone=?)
               )
             order by created_at
             limit 10
            """, (rs, n) -> new PatientSummary(
                rs.getObject("id", UUID.class), rs.getString("medical_record_number"),
                rs.getString("given_name"), rs.getString("middle_name"), rs.getString("family_name"),
                rs.getObject("date_of_birth", LocalDate.class), rs.getString("phone"), rs.getString("record_status")),
            facilityId, tenant, input.dateOfBirth(), input.dateOfBirth(), given, family, phone, phone);
        if (!possible.isEmpty()) {
            throw new PossibleDuplicateException(possible);
        }

        String mrn = jdbc.queryForObject("select medhub_next_number(?, 'MRN')", String.class, facilityId);
        UUID actor = actorUserId(tenant);
        UUID id = jdbc.queryForObject("""
            insert into patient_records (
              tenant_id,facility_id,medical_record_number,given_name,middle_name,family_name,
              date_of_birth,birth_date_estimated,administrative_sex,phone,email,address_line,
              district,province,country_code,preferred_language,created_by
            ) values (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?) returning id
            """, UUID.class, tenant, facilityId, mrn, given, clean(input.middleName()), family,
            input.dateOfBirth(), input.birthDateEstimated(), input.administrativeSex(),
            phone, clean(input.email()), clean(input.addressLine()), clean(input.district()),
            clean(input.province()), input.countryCode() == null ? "RW" : input.countryCode().toUpperCase(java.util.Locale.ROOT),
            input.preferredLanguage() == null ? "en" : input.preferredLanguage(), actor);

        jdbc.update("""
            insert into patient_facility_access(tenant_id,facility_id,patient_id,granted_by,grant_reason)
            values(?,?,?,?,'REGISTRATION')
            """, tenant, facilityId, id, actor);

        if (input.identifierType() != null && !input.identifierType().isBlank()) {
            String value = input.identifierValue() == null ? "" : input.identifierValue().trim();
            if (value.isBlank()) throw new IllegalArgumentException("Identifier value is required when identifier type is supplied");
            jdbc.update("""
                insert into patient_identifiers(
                  tenant_id,facility_id,patient_id,identifier_type,assigning_authority,
                  identifier_value,normalized_value,is_primary
                ) values (?,?,?,?,?,?,?,true)
                """, tenant, facilityId, id, input.identifierType().trim().toUpperCase(java.util.Locale.ROOT),
                input.assigningAuthority() == null ? "LOCAL" : input.assigningAuthority().trim(),
                value, value.replaceAll("\\s+", "").toUpperCase(java.util.Locale.ROOT));
        }
        audit.record("patient.registered", "patient", id.toString(), AuditEventService.Outcome.SUCCESS,
            null, null, facilityId, Map.of("medical_record_number", mrn));
        return new PatientSummary(id, mrn, given, clean(input.middleName()), family,
            input.dateOfBirth(), phone, "ACTIVE");
    }

    @Transactional
    public UUID openDuplicateReview(UUID facilityId, UUID candidateId, UUID possibleMatchId, String reason) {
        require(facilityId, "patient.duplicate.review");
        if (candidateId.equals(possibleMatchId)) throw new IllegalArgumentException("A patient cannot be matched to itself");
        if (!StringUtils.hasText(reason) || reason.trim().length() < 5) {
            throw new IllegalArgumentException("A review reason of at least five characters is required");
        }
        UUID id = jdbc.queryForObject("""
            insert into patient_duplicate_reviews(
              tenant_id,facility_id,candidate_patient_id,possible_match_patient_id,match_basis,review_reason
            )
            select ?,?,?,?,jsonb_build_array('MANUAL_REVIEW'),?
             where exists(select 1 from patient_facility_access where tenant_id=? and facility_id=? and patient_id=? and access_status='ACTIVE')
               and exists(select 1 from patient_facility_access where tenant_id=? and facility_id=? and patient_id=? and access_status='ACTIVE')
            returning id
            """, UUID.class, tenant(), facilityId, candidateId, possibleMatchId,
            tenant(), facilityId, candidateId, tenant(), facilityId, possibleMatchId);
        audit.record("patient.duplicate_review.opened", "patient_duplicate_review", id.toString(),
            AuditEventService.Outcome.SUCCESS, "HUMAN_REVIEW", null, facilityId, Map.of("reason", reason.trim()));
        return id;
    }

    @Transactional
    public void grantFacilityAccess(UUID sourceFacilityId, UUID patientId, UUID targetFacilityId, String reason) {
        require(sourceFacilityId, "patient.read");
        require(targetFacilityId, "patient.access.manage");
        if (sourceFacilityId.equals(targetFacilityId)) throw new IllegalArgumentException("Source and target facilities must differ");
        if (!java.util.Set.of("CARE_TRANSFER", "CONTINUITY_OF_CARE", "RECORDS_REQUEST").contains(reason)) {
            throw new IllegalArgumentException("A supported patient-access reason is required");
        }
        UUID tenant = tenant();
        UUID actor = actorUserId(tenant);
        Integer sourceCount = jdbc.queryForObject("""
            select count(*) from patient_facility_access
             where tenant_id=? and facility_id=? and patient_id=? and access_status='ACTIVE'
            """, Integer.class, tenant, sourceFacilityId, patientId);
        if (sourceCount == null || sourceCount != 1) throw new IllegalArgumentException("Patient is not accessible from the source facility");
        jdbc.update("""
            insert into patient_facility_access(tenant_id,facility_id,patient_id,granted_by,grant_reason)
            values(?,?,?,?,?) on conflict(tenant_id,facility_id,patient_id)
            do update set access_status='ACTIVE',grant_reason=excluded.grant_reason,
              granted_by=excluded.granted_by,granted_at=now(),revoked_by=null,revoked_at=null
            """, tenant, targetFacilityId, patientId, actor, reason);
        audit.record("patient.facility_access.granted", "patient", patientId.toString(),
            AuditEventService.Outcome.SUCCESS, reason, null, targetFacilityId,
            Map.of("source_facility_id", sourceFacilityId.toString()));
    }

    @Transactional
    public void revokeFacilityAccess(UUID facilityId, UUID patientId, String reason) {
        require(facilityId, "patient.access.manage");
        if (!StringUtils.hasText(reason) || reason.trim().length() < 5) {
            throw new IllegalArgumentException("A reason of at least five characters is required");
        }
        UUID tenant = tenant();
        Boolean activeClinicalWork = jdbc.queryForObject("""
            select exists(
              select 1 from encounters
               where tenant_id=? and facility_id=? and patient_id=? and status in ('OPEN','IN_PROGRESS')
              union all
              select 1 from appointments
               where tenant_id=? and facility_id=? and patient_id=? and status in ('BOOKED','CONFIRMED','CHECKED_IN','IN_SERVICE')
            )
            """, Boolean.class, tenant, facilityId, patientId, tenant, facilityId, patientId);
        if (Boolean.TRUE.equals(activeClinicalWork)) {
            throw new IllegalStateException("Patient access cannot be revoked while active clinical work exists");
        }
        UUID actor = actorUserId(tenant);
        if (jdbc.update("""
            update patient_facility_access
               set access_status='REVOKED',revoked_by=?,revoked_at=now()
             where tenant_id=? and facility_id=? and patient_id=? and access_status='ACTIVE'
            """, actor, tenant, facilityId, patientId) != 1) {
            throw new IllegalArgumentException("Active patient facility access was not found");
        }
        audit.record("patient.facility_access.revoked", "patient", patientId.toString(),
            AuditEventService.Outcome.SUCCESS, "REASON_RECORDED", null, facilityId,
            Map.of("reason", reason.trim()));
    }

    private void require(UUID facilityId, String permission) {
        if (TenantContext.getTenantId() == null) throw new IllegalStateException("Tenant context is required");
        if (!authorization.hasPermission(facilityId, permission)) throw new org.springframework.security.access.AccessDeniedException("Permission denied");
    }

    private UUID tenant() {
        UUID tenant = TenantContext.getTenantId();
        if (tenant == null) throw new IllegalStateException("Tenant context is required");
        return tenant;
    }

    private UUID actorUserId(UUID tenant) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (!(auth instanceof JwtAuthenticationToken jwt)) throw new IllegalStateException("Authenticated OIDC identity is required");
        String issuer = jwt.getToken().getIssuer() == null ? null : jwt.getToken().getIssuer().toString();
        String subject = jwt.getToken().getSubject();
        return jdbc.queryForObject("""
            select u.id from app_users u
              join tenant_memberships m on m.user_id=u.id
             where m.tenant_id=? and m.membership_status='ACTIVE'
               and u.status='ACTIVE' and u.identity_issuer=? and u.identity_subject=?
            """, UUID.class, tenant, issuer, subject);
    }

    private static String clean(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    public record RegisterPatient(
        String givenName, String middleName, String familyName, LocalDate dateOfBirth,
        boolean birthDateEstimated, String administrativeSex, String phone, String email,
        String addressLine, String district, String province, String countryCode,
        String preferredLanguage, String identifierType, String identifierValue, String assigningAuthority) {}

    public record PatientSummary(UUID id, String medicalRecordNumber, String givenName,
        String middleName, String familyName, LocalDate dateOfBirth, String phone, String status) {}

    public static class PossibleDuplicateException extends RuntimeException {
        private final List<PatientSummary> candidates;
        public PossibleDuplicateException(List<PatientSummary> candidates) {
            super("Potential duplicate patient records require human review before registration");
            this.candidates = List.copyOf(candidates);
        }
        public List<PatientSummary> candidates() { return candidates; }
    }
}
