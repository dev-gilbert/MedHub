package rw.medhub.patient;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import rw.medhub.platform.audit.AuditEventService;
import rw.medhub.platform.security.MedHubAuthorization;
import rw.medhub.platform.tenant.TenantContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

/** Governed representative authority and append-only consent use cases. */
@Service
public class PatientGovernanceService {
    private static final Set<String> AUTHORITY_TYPES = Set.of(
        "PARENTAL_RESPONSIBILITY","LEGAL_GUARDIAN","COURT_APPOINTED","PATIENT_DELEGATE","OTHER_VERIFIED");
    private static final Set<String> SCOPES = Set.of(
        "APPOINTMENT_ASSISTANCE","REGISTRATION_ASSISTANCE","COMMUNICATION","RECORD_ACCESS","PORTAL_PROXY","CONSENT_DECISION");
    private static final Set<String> VERIFICATION_METHODS = Set.of(
        "DOCUMENT_REVIEW","FACILITY_ATTESTATION","COURT_ORDER","OTHER_APPROVED");
    private static final Set<String> CONSENT_STATUSES = Set.of("GRANTED","REFUSED","WITHDRAWN","EXPIRED");
    private static final Set<String> CAPTURE_METHODS = Set.of("IN_PERSON","PAPER_DIGITIZED","PATIENT_PORTAL","AUTHORIZED_PROXY");

    private final JdbcTemplate jdbc;
    private final MedHubAuthorization authorization;
    private final AuditEventService audit;

    public PatientGovernanceService(JdbcTemplate jdbc, MedHubAuthorization authorization, AuditEventService audit) {
        this.jdbc = jdbc;
        this.authorization = authorization;
        this.audit = audit;
    }

    @Transactional
    public UUID createAuthority(UUID facilityId, UUID patientId, AuthorityInput input) {
        require(facilityId, "patient.representative.manage");
        if (!AUTHORITY_TYPES.contains(input.authorityType()) || !VERIFICATION_METHODS.contains(input.verificationMethod()))
            throw new IllegalArgumentException("Unsupported representative authority or verification method");
        if (input.scopes() == null || input.scopes().isEmpty() || !SCOPES.containsAll(input.scopes()))
            throw new IllegalArgumentException("At least one supported representative scope is required");
        if (input.validUntil() != null && !input.validUntil().isAfter(input.validFrom() == null ? OffsetDateTime.now() : input.validFrom()))
            throw new IllegalArgumentException("Representative authority expiry must follow its effective date");
        UUID tenant = tenant();
        UUID actor = actorUserId(tenant);
        Integer relationshipCount = jdbc.queryForObject("""
            select count(*) from patient_relationships
             where tenant_id=? and facility_id=? and patient_id=? and id=?
               and relationship_type <> 'EMERGENCY_CONTACT'
               and revoked_at is null and (valid_until is null or valid_until>now())
               and exists(select 1 from patient_facility_access a where a.tenant_id=patient_relationships.tenant_id
                 and a.facility_id=patient_relationships.facility_id and a.patient_id=patient_relationships.patient_id
                 and a.access_status='ACTIVE')
               and exists(select 1 from patient_records p where p.tenant_id=patient_relationships.tenant_id
                 and p.facility_id=patient_relationships.facility_id and p.id=patient_relationships.patient_id
                 and p.record_status='ACTIVE')
            """, Integer.class, tenant, facilityId, patientId, input.relationshipId());
        if (relationshipCount == null || relationshipCount != 1)
            throw new IllegalArgumentException("An active, non-emergency patient relationship is required");
        UUID id = jdbc.queryForObject("""
            insert into patient_representative_authorities(
              tenant_id,facility_id,patient_id,relationship_id,authority_type,scopes,evidence_reference,
              verification_method,verified_by,verified_at,valid_from,valid_until
            ) values(?,?,?,?,?,?,?, ?,?,now(),coalesce(?,now()),?)
            returning id
            """, UUID.class, tenant, facilityId, patientId, input.relationshipId(), input.authorityType(),
            input.scopes().toArray(String[]::new), clean(input.evidenceReference()), input.verificationMethod(),
            actor, input.validFrom(), input.validUntil());
        audit.record("patient.representative.authority.created","patient_representative_authority",id.toString(),
            AuditEventService.Outcome.SUCCESS,"INDEPENDENT_AUTHORITY_VERIFICATION",null,facilityId,
            Map.of("patient_id",patientId.toString(),"scope_count",input.scopes().size()));
        return id;
    }

    /** Replace, never overwrite, a verified authority. The previous verifier cannot re-verify it. */
    @Transactional
    public UUID reverifyAuthority(UUID facilityId, UUID patientId, UUID authorityId, String reason, AuthorityInput input) {
        require(facilityId,"patient.representative.manage");
        if(!StringUtils.hasText(reason) || reason.trim().length()<5)
            throw new IllegalArgumentException("A meaningful re-verification reason is required");
        UUID tenant=tenant(), actor=actorUserId(tenant);
        List<Map<String,Object>> rows=jdbc.queryForList("""
            select relationship_id, verified_by, revoked_at
              from patient_representative_authorities
             where tenant_id=? and facility_id=? and patient_id=? and id=?
             for update
            """,tenant,facilityId,patientId,authorityId);
        if(rows.size()!=1 || rows.get(0).get("revoked_at")!=null)
            throw new IllegalArgumentException("Unrevoked authority was not found");
        if(actor.equals(rows.get(0).get("verified_by")))
            throw new AccessDeniedException("Re-verification requires a different verifier");
        if(!rows.get(0).get("relationship_id").equals(input.relationshipId()))
            throw new IllegalArgumentException("Re-verification must retain the original relationship");
        UUID replacement=createAuthority(facilityId,patientId,input);
        revokeAuthority(facilityId,patientId,authorityId,"Re-verified: "+reason.trim());
        audit.record("patient.representative.authority.reverified","patient_representative_authority",replacement.toString(),
            AuditEventService.Outcome.SUCCESS,"INDEPENDENT_REVERIFICATION",null,facilityId,
            Map.of("previous_authority_id",authorityId.toString(),"reason",reason.trim()));
        return replacement;
    }

    @Transactional
    public void revokeAuthority(UUID facilityId, UUID patientId, UUID authorityId, String reason) {
        require(facilityId, "patient.representative.manage");
        if (!StringUtils.hasText(reason) || reason.trim().length()<5)
            throw new IllegalArgumentException("A meaningful revocation reason is required");
        UUID tenant=tenant(), actor=actorUserId(tenant);
        int changed=jdbc.update("""
            update patient_representative_authorities
               set revoked_by=?,revoked_at=now(),revocation_reason=?
             where tenant_id=? and facility_id=? and patient_id=? and id=?
               and revoked_at is null
            """,actor,reason.trim(),tenant,facilityId,patientId,authorityId);
        if(changed!=1) throw new IllegalArgumentException("Active representative authority was not found");
        audit.record("patient.representative.authority.revoked","patient_representative_authority",authorityId.toString(),
            AuditEventService.Outcome.SUCCESS,"REASON_RECORDED",null,facilityId,Map.of("reason",reason.trim()));
    }

    @Transactional
    public UUID recordConsent(UUID facilityId, UUID patientId, ConsentInput input) {
        require(facilityId,"patient.consent.capture");
        if(!CONSENT_STATUSES.contains(input.status()) || !CAPTURE_METHODS.contains(input.captureMethod()))
            throw new IllegalArgumentException("Unsupported consent status or capture method");
        if(!StringUtils.hasText(input.consentType()) || !StringUtils.hasText(input.purposeCode())
            || !StringUtils.hasText(input.policyVersion()))
            throw new IllegalArgumentException("Consent type, purpose and policy version are required");
        if(input.expiresAt()!=null && !input.expiresAt().isAfter(input.effectiveAt()==null?OffsetDateTime.now():input.effectiveAt()))
            throw new IllegalArgumentException("Consent expiry must follow its effective date");
        UUID tenant=tenant(), actor=actorUserId(tenant);
        requirePatientAccess(tenant,facilityId,patientId);
        // Use the same lock order as downstream processing: consent key first, then
        // representative relationship/authority rows. This serializes capture against
        // consent-dependent processing and prevents a concurrent revocation from
        // leaving a newly captured event attached to an authority that was already revoked.
        lockConsent(tenant,facilityId,patientId,input.consentType(),input.purposeCode());
        UUID authorityId=input.representativeAuthorityId();
        if("AUTHORIZED_PROXY".equals(input.captureMethod())) {
            if(authorityId==null) throw new IllegalArgumentException("Proxy consent requires a verified representative authority");
            List<UUID> allowed=jdbc.queryForList("""
                select a.id from patient_representative_authorities a
                  join patient_relationships r on r.tenant_id=a.tenant_id and r.id=a.relationship_id
                    and r.facility_id=a.facility_id and r.patient_id=a.patient_id
                 where a.tenant_id=? and a.facility_id=? and a.patient_id=? and a.id=?
                   and a.revoked_at is null and a.valid_from<=now()
                   and (a.valid_until is null or a.valid_until>now())
                   and r.revoked_at is null and r.valid_from<=now()
                   and (r.valid_until is null or r.valid_until>now())
                   and r.relationship_type<>'EMERGENCY_CONTACT'
                   and a.scopes @> ARRAY['CONSENT_DECISION']::text[]
                   and a.verified_by<>?
                 for share of r,a
                """,UUID.class,tenant,facilityId,patientId,authorityId,actor);
            if(allowed.size()!=1) throw new AccessDeniedException("Representative is not authorized to make consent decisions");
        } else if(authorityId!=null) {
            throw new IllegalArgumentException("Representative authority is only valid for proxy consent capture");
        }
        UUID id=jdbc.queryForObject("""
            insert into patient_consent_events(
              tenant_id,facility_id,patient_id,consent_type,purpose_code,status,scope,policy_version,
              form_version,captured_by,representative_authority_id,capture_method,evidence_reference,
              effective_at,expires_at
            ) values(?,?,?,?,?,?,cast(? as jsonb),?,?,?,?,?,?,coalesce(?,now()),?)
            returning id
            """,UUID.class,tenant,facilityId,patientId,input.consentType(),input.purposeCode(),input.status(),
            input.scopeJson()==null?"{}":input.scopeJson(),input.policyVersion(),clean(input.formVersion()),actor,
            authorityId,input.captureMethod(),clean(input.evidenceReference()),input.effectiveAt(),input.expiresAt());
        audit.record("patient.consent.event.recorded","patient_consent_event",id.toString(),
            AuditEventService.Outcome.SUCCESS,input.status(),null,facilityId,
            Map.of("patient_id",patientId.toString(),"consent_type",input.consentType(),"purpose_code",input.purposeCode()));
        return id;
    }

    /** Read-only purpose-specific state. This is not itself a processing authorization:
     * callers must also enforce scope, policy version, access and applicable legal basis. */
    @Transactional(readOnly=true)
    public Map<String,Object> effectiveConsent(UUID facilityId, UUID patientId, String consentType, String purposeCode) {
        require(facilityId,"patient.consent.read");
        UUID tenant=tenant();
        requirePatientAccess(tenant,facilityId,patientId);
        if(!StringUtils.hasText(consentType) || !StringUtils.hasText(purposeCode))
            throw new IllegalArgumentException("Consent type and purpose are required");
        List<Map<String,Object>> rows=jdbc.queryForList("""
            select id, status, policy_version, scope, effective_at, expires_at,
                   (representative_authority_id is null or exists (
                       select 1 from patient_representative_authorities a
                       join patient_relationships r on r.tenant_id=a.tenant_id and r.facility_id=a.facility_id
                         and r.patient_id=a.patient_id and r.id=a.relationship_id
                       where a.tenant_id=e.tenant_id and a.facility_id=e.facility_id and a.patient_id=e.patient_id
                         and a.id=e.representative_authority_id and a.revoked_at is null
                         and a.valid_from<=now() and (a.valid_until is null or a.valid_until>now())
                         and a.scopes @> ARRAY['CONSENT_DECISION']::text[]
                         and r.revoked_at is null and r.valid_from<=now()
                         and (r.valid_until is null or r.valid_until>now()) and r.relationship_type<>'EMERGENCY_CONTACT'
                   )) as authority_valid,
                   count(*) over (partition by effective_at) as same_time_count,
                   (expires_at is not null and expires_at<=now()) as expired
              from patient_consent_events e
             where tenant_id=? and facility_id=? and patient_id=?
               and consent_type=? and purpose_code=? and effective_at<=now()
             order by effective_at desc,created_at desc,id desc
             limit 1
            """,tenant,facilityId,patientId,consentType,purposeCode);
        if(rows.isEmpty()) return Map.of("state","NO_DECISION");
        Map<String,Object> row=rows.get(0);
        if(((Number)row.get("same_time_count")).longValue()>1)
            return Map.of("state","AMBIGUOUS");
        String state=(String)row.get("status");
        if("GRANTED".equals(state) && Boolean.TRUE.equals(row.get("expired"))) state="EXPIRED";
        else if("GRANTED".equals(state) && !Boolean.TRUE.equals(row.get("authority_valid"))) state="AUTHORITY_INVALID";
        row.put("state",state);
        return row;
    }

    /** For optional processing whose approved legal basis is consent. The caller must
     * perform the protected database operation in the same transaction, after this check.
     * Never use this as a substitute for clinical access or other legal-basis decisions. */
    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.MANDATORY)
    public boolean hasProcessingConsent(UUID facilityId, UUID patientId, String consentType,
                                        String purposeCode, String policyVersion, String requiredScopeJson) {
        if(!StringUtils.hasText(policyVersion) || !StringUtils.hasText(requiredScopeJson))
            throw new IllegalArgumentException("Policy version and explicit scope are required");
        UUID tenant=tenant();
        lockConsent(tenant,facilityId,patientId,consentType,purposeCode);
        // Lock the authority and its relationship until the protected operation commits.
        // Revocation updates these same rows, so it cannot race past this decision.
        Map<String,Object> decision=effectiveConsent(facilityId,patientId,consentType,purposeCode);
        if ("GRANTED".equals(decision.get("state"))) {
            List<UUID> authorities=jdbc.queryForList("""
                select representative_authority_id from patient_consent_events
                 where tenant_id=? and facility_id=? and patient_id=? and id=?
                   and representative_authority_id is not null
                """,UUID.class,tenant,facilityId,patientId,decision.get("id"));
            if (!authorities.isEmpty()) {
                UUID authority=authorities.get(0);
                jdbc.query("""
                    select r.id from patient_relationships r
                      join patient_representative_authorities a
                        on a.tenant_id=r.tenant_id and a.facility_id=r.facility_id
                       and a.patient_id=r.patient_id and a.relationship_id=r.id
                     where a.tenant_id=? and a.facility_id=? and a.patient_id=? and a.id=? for share of r
                    """,rs->{},tenant,facilityId,patientId,authority);
                jdbc.query("""
                    select id from patient_representative_authorities
                     where tenant_id=? and facility_id=? and patient_id=? and id=? for share
                    """,rs->{},tenant,facilityId,patientId,authority);
                // Re-read after locks because a revocation may have committed before lock acquisition.
                decision=effectiveConsent(facilityId,patientId,consentType,purposeCode);
            }
        }
        if(!"GRANTED".equals(decision.get("state")) || !policyVersion.equals(decision.get("policy_version")))
            return false;
        Boolean matches=jdbc.queryForObject("""
            select scope @> cast(? as jsonb) and cast(? as jsonb) <> '{}'::jsonb
              from patient_consent_events where tenant_id=? and facility_id=? and patient_id=? and id=?
            """,Boolean.class,requiredScopeJson,requiredScopeJson,tenant,facilityId,patientId,decision.get("id"));
        return Boolean.TRUE.equals(matches);
    }

    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.MANDATORY)
    public void requireProcessingConsent(UUID facilityId, UUID patientId, String consentType,
                                         String purposeCode, String policyVersion, String requiredScopeJson) {
        if(!hasProcessingConsent(facilityId,patientId,consentType,purposeCode,policyVersion,requiredScopeJson))
            throw new AccessDeniedException("No current consent with sufficient scope for this processing purpose");
    }

    private void lockConsent(UUID tenant, UUID facility, UUID patient, String type, String purpose) {
        // Transaction-scoped lock shared by consent capture and consent-dependent processing.
        String key=tenant+":"+facility+":"+patient+":"+type.length()+":"+type+":"+purpose;
        jdbc.query("select pg_advisory_xact_lock(hashtextextended(?,0))",rs->{},key);
    }

    @Transactional(readOnly=true)
    public List<Map<String,Object>> consentHistory(UUID facilityId, UUID patientId) {
        require(facilityId,"patient.consent.read");
        return jdbc.queryForList("""
            select id,consent_type,purpose_code,status,scope,policy_version,form_version,
                   captured_by,representative_authority_id,capture_method,evidence_reference,effective_at,expires_at,created_at
              from patient_consent_events
             where tenant_id=? and facility_id=? and patient_id=?
               and exists(select 1 from patient_facility_access a where a.tenant_id=patient_consent_events.tenant_id
                 and a.facility_id=patient_consent_events.facility_id and a.patient_id=patient_consent_events.patient_id
                 and a.access_status='ACTIVE')
             order by effective_at desc,created_at desc
            """,tenant(),facilityId,patientId);
    }


    @Transactional(readOnly=true)
    public List<Map<String,Object>> relationships(UUID facilityId,UUID patientId) {
        require(facilityId,"patient.read");
        requirePatientAccess(tenant(),facilityId,patientId);
        return jdbc.queryForList("""
          select id,relationship_type,related_patient_id,contact_name,contact_phone,
                 valid_from,valid_until,authorization_scope,revoked_at,created_at
            from patient_relationships
           where tenant_id=? and facility_id=? and patient_id=?
           order by created_at desc,id
          """,tenant(),facilityId,patientId);
    }

    @Transactional
    public UUID createRelationship(UUID facilityId,UUID patientId,RelationshipInput input) {
        require(facilityId,"patient.representative.manage");
        requirePatientAccess(tenant(),facilityId,patientId);
        Set<String> types=Set.of("GUARDIAN","PARENT","CHILD","SPOUSE","CAREGIVER","EMERGENCY_CONTACT","PROXY");
        Set<String> scopes=Set.of("CONTACT_ONLY","APPOINTMENTS","RECORD_ACCESS","PORTAL_PROXY");
        if(!types.contains(input.relationshipType()) || !scopes.contains(input.authorizationScope()))
            throw new IllegalArgumentException("Unsupported relationship type or scope");
        if(input.relatedPatientId()==null && !StringUtils.hasText(input.contactName()))
            throw new IllegalArgumentException("Provide a related patient or representative contact name");
        if(input.relatedPatientId()!=null && input.relatedPatientId().equals(patientId))
            throw new IllegalArgumentException("A patient cannot be their own representative");
        if(input.validUntil()!=null && !input.validUntil().isAfter(input.validFrom()==null?OffsetDateTime.now():input.validFrom()))
            throw new IllegalArgumentException("Relationship expiry must follow its effective date");
        if(input.relatedPatientId()!=null) {
            Integer relatedAccess=jdbc.queryForObject("""
              select count(*) from patient_records p join patient_facility_access a
                on a.tenant_id=p.tenant_id and a.patient_id=p.id
               where p.tenant_id=? and p.id=? and p.record_status='ACTIVE'
                 and a.facility_id=? and a.access_status='ACTIVE'
              """,Integer.class,tenant(),input.relatedPatientId(),facilityId);
            if(relatedAccess==null||relatedAccess!=1)
                throw new IllegalArgumentException("Related representative must be an active patient identity accessible at this facility");
        }
        if("EMERGENCY_CONTACT".equals(input.relationshipType()) && !"CONTACT_ONLY".equals(input.authorizationScope()))
            throw new IllegalArgumentException("Emergency contacts cannot receive record or portal access");
        UUID id=jdbc.queryForObject("""
          insert into patient_relationships(tenant_id,facility_id,patient_id,related_patient_id,
            relationship_type,contact_name,contact_phone,valid_from,valid_until,authorization_scope)
          values(?,?,?,?,?,?,?,?,?,?) returning id
          """,UUID.class,tenant(),facilityId,patientId,input.relatedPatientId(),input.relationshipType(),
          clean(input.contactName()),clean(input.contactPhone()),input.validFrom()==null?OffsetDateTime.now():input.validFrom(),
          input.validUntil(),input.authorizationScope());
        audit.record("patient.relationship.created","patient_relationship",id.toString(),
          AuditEventService.Outcome.SUCCESS,"RELATIONSHIP_RECORDED",null,facilityId,
          Map.of("patient_id",patientId.toString(),"relationship_type",input.relationshipType()));
        return id;
    }


    @Transactional
    public void revokeRelationship(UUID facilityId,UUID patientId,UUID relationshipId,String reason) {
        require(facilityId,"patient.representative.manage");
        if(!StringUtils.hasText(reason)||reason.trim().length()<5)
            throw new IllegalArgumentException("A meaningful relationship revocation reason is required");
        UUID tenant=tenant(),actor=actorUserId(tenant);
        int changed=jdbc.update("""
          update patient_relationships set revoked_at=now()
           where tenant_id=? and facility_id=? and patient_id=? and id=? and revoked_at is null
          """,tenant,facilityId,patientId,relationshipId);
        if(changed!=1)throw new IllegalArgumentException("Active patient relationship was not found");
        jdbc.update("""
          update patient_representative_authorities set revoked_by=?,revoked_at=now(),revocation_reason=?
           where tenant_id=? and facility_id=? and patient_id=? and relationship_id=? and revoked_at is null
          """,actor,"Underlying relationship revoked: "+reason.trim(),tenant,facilityId,patientId,relationshipId);
        audit.record("patient.relationship.revoked","patient_relationship",relationshipId.toString(),
          AuditEventService.Outcome.SUCCESS,"REASON_RECORDED",null,facilityId,Map.of("reason",reason.trim()));
    }

    @Transactional(readOnly=true)
    public List<Map<String,Object>> authorities(UUID facilityId,UUID patientId) {
        require(facilityId,"patient.representative.manage");
        requirePatientAccess(tenant(),facilityId,patientId);
        return jdbc.queryForList("""
          select id,relationship_id,authority_type,scopes,evidence_reference,verification_method,
                 verified_by,verified_at,valid_from,valid_until,revoked_by,revoked_at,revocation_reason,created_at
            from patient_representative_authorities
           where tenant_id=? and facility_id=? and patient_id=?
           order by created_at desc,id
          """,tenant(),facilityId,patientId);
    }

    private void requirePatientAccess(UUID tenant,UUID facilityId,UUID patientId) {
        Integer count=jdbc.queryForObject("""
            select count(*) from patient_facility_access a
             join patient_records p on p.tenant_id=a.tenant_id and p.id=a.patient_id
             where a.tenant_id=? and a.facility_id=? and a.patient_id=? and a.access_status='ACTIVE'
               and p.record_status='ACTIVE'
            """,Integer.class,tenant,facilityId,patientId);
        if(count==null || count!=1) throw new org.springframework.dao.EmptyResultDataAccessException("Patient is not accessible at this facility",1);
    }
    private void require(UUID facilityId,String permission) {
        if(tenant()==null) throw new IllegalStateException("Tenant context is required");
        if(!authorization.hasPermission(facilityId,permission)) throw new AccessDeniedException("Permission denied");
    }
    private UUID tenant() {
        UUID id=TenantContext.getTenantId();
        if(id==null) throw new IllegalStateException("Tenant context is required");
        return id;
    }
    private UUID actorUserId(UUID tenant) {
        Authentication auth=SecurityContextHolder.getContext().getAuthentication();
        if(!(auth instanceof JwtAuthenticationToken jwt)) throw new IllegalStateException("Authenticated OIDC identity is required");
        String issuer=jwt.getToken().getIssuer()==null?null:jwt.getToken().getIssuer().toString();
        return jdbc.queryForObject("""
            select u.id from app_users u join tenant_memberships m on m.user_id=u.id
             where m.tenant_id=? and m.membership_status='ACTIVE' and u.status='ACTIVE'
               and u.identity_issuer=? and u.identity_subject=?
            """,UUID.class,tenant,issuer,jwt.getToken().getSubject());
    }
    private static String clean(String s){return s==null||s.isBlank()?null:s.trim();}

    public record RelationshipInput(UUID relatedPatientId,String relationshipType,String contactName,String contactPhone,String authorizationScope,OffsetDateTime validFrom,OffsetDateTime validUntil) {}
    public record AuthorityInput(UUID relationshipId,String authorityType,List<String> scopes,String evidenceReference,
        String verificationMethod,OffsetDateTime validFrom,OffsetDateTime validUntil) {}
    public record ConsentInput(String consentType,String purposeCode,String status,String scopeJson,
        String policyVersion,String formVersion,String captureMethod,UUID representativeAuthorityId,
        String evidenceReference,OffsetDateTime effectiveAt,OffsetDateTime expiresAt) {}
}
