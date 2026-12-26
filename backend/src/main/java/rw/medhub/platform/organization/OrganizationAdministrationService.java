package rw.medhub.platform.organization;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import rw.medhub.platform.audit.AuditEventService;
import rw.medhub.platform.invitation.InvitationService;
import rw.medhub.platform.security.MedHubAuthorization;
import rw.medhub.platform.tenant.TenantContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

@Service
public class OrganizationAdministrationService {
    private final JdbcTemplate jdbc;
    private final MedHubAuthorization authorization;
    private final AuditEventService audit;
    private final InvitationService invitations;

    public OrganizationAdministrationService(JdbcTemplate jdbc, MedHubAuthorization authorization,
            AuditEventService audit, InvitationService invitations) {
        this.jdbc = jdbc; this.authorization = authorization; this.audit = audit; this.invitations = invitations;
    }

    @Transactional(readOnly = true)
    public OrganizationProfile profile(UUID facilityId) {
        require(facilityId, "organization.read");
        UUID tenant = tenant();
        return jdbc.queryForObject("""
            select id, legal_name, display_name, country_code, status, registration_number,
                   tax_identification_number, contact_email, contact_phone
              from organizations where id = ?
            """, (rs,n) -> new OrganizationProfile(rs.getObject("id",UUID.class),rs.getString("legal_name"),
            rs.getString("display_name"),rs.getString("country_code"),rs.getString("status"),
            rs.getString("registration_number"),rs.getString("tax_identification_number"),
            rs.getString("contact_email"),rs.getString("contact_phone")), tenant);
    }

    @Transactional(readOnly = true)
    public List<Facility> facilities() {
        UUID tenant = tenant();
        List<Facility> rows = jdbc.query("""
            select id,code,name,facility_type,status,address_line,district,province,phone,email
              from facilities where tenant_id=? order by name
            """, (rs,n) -> new Facility(rs.getObject("id",UUID.class),rs.getString("code"),rs.getString("name"),
            rs.getString("facility_type"),rs.getString("status"),rs.getString("address_line"),
            rs.getString("district"),rs.getString("province"),rs.getString("phone"),rs.getString("email")), tenant);
        return rows.stream().filter(f -> authorization.hasPermission(f.id(),"facility.read")).toList();
    }

    @Transactional
    public Facility createFacility(FacilityInput in) {
        require(null,"facility.manage"); UUID tenant=tenant(); String code=code(in.code());
        UUID id=jdbc.queryForObject("""
            insert into facilities(tenant_id,code,name,facility_type,address_line,district,province,phone,email)
            values(?,?,?,?,?,?,?,?,?) returning id
            """,UUID.class,tenant,code,in.name().trim(),in.facilityType().toUpperCase(java.util.Locale.ROOT),
            clean(in.addressLine()),clean(in.district()),clean(in.province()),clean(in.phone()),email(in.email()));
        // Organization-wide administrators receive facility membership for each new branch.
        jdbc.update("""
            insert into facility_memberships(tenant_id,facility_id,membership_id)
            select distinct assignment.tenant_id, ?, assignment.membership_id
              from membership_role_assignments assignment
              join tenant_memberships membership
                on membership.tenant_id = assignment.tenant_id
               and membership.id = assignment.membership_id
              join app_users app_user on app_user.id = membership.user_id
              join tenant_roles role
                on role.tenant_id = assignment.tenant_id and role.id = assignment.role_id
             where assignment.tenant_id = ? and assignment.facility_id is null
               and assignment.revoked_at is null
               and membership.membership_status = 'ACTIVE'
               and app_user.status = 'ACTIVE' and role.is_active = true
            on conflict do nothing
            """, id, tenant);
        audit.record("facility.created","facility",id.toString(),AuditEventService.Outcome.SUCCESS,
            null,null,id,Map.of("facility_code",code));
        return facility(id);
    }

    @Transactional
    public void facilityStatus(UUID facilityId, String requestedStatus) {
        require(facilityId, "facility.manage");
        UUID tenant = tenant();
        String state = status(requestedStatus);
        jdbc.queryForObject("select id from organizations where id = ? for update", UUID.class, tenant);
        if ("INACTIVE".equals(state)) {
            Boolean anotherActiveFacility = jdbc.queryForObject("""
                select exists(select 1 from facilities
                               where tenant_id = ? and id <> ? and status = 'ACTIVE')
                """, Boolean.class, tenant, facilityId);
            if (!Boolean.TRUE.equals(anotherActiveFacility)) {
                throw new IllegalStateException("An organization must retain at least one active facility");
            }
        }
        if (jdbc.update("""
            update facilities set status = ?, updated_at = now()
             where tenant_id = ? and id = ?
            """, state, tenant, facilityId) != 1) {
            throw new IllegalArgumentException("Facility not found");
        }
        audit.record("facility.status_changed", "facility", facilityId.toString(),
            AuditEventService.Outcome.SUCCESS, null, null, facilityId, Map.of("status", state));
    }

    @Transactional(readOnly = true)
    public List<Department> departments(UUID facilityId) {
        require(facilityId,"department.read"); UUID tenant=tenant();
        return jdbc.query("""
            select id,facility_id,code,name,department_type,status from departments
             where tenant_id=? and facility_id=? order by name
            """,(rs,n)->new Department(rs.getObject("id",UUID.class),rs.getObject("facility_id",UUID.class),
            rs.getString("code"),rs.getString("name"),rs.getString("department_type"),rs.getString("status")),tenant,facilityId);
    }

    @Transactional
    public Department createDepartment(UUID facilityId, DepartmentInput in) {
        require(facilityId,"department.manage"); UUID tenant=tenant(); activeFacility(facilityId);
        String code=code(in.code());
        UUID id=jdbc.queryForObject("""
            insert into departments(tenant_id,facility_id,code,name,department_type)
            values(?,?,?,?,?) returning id
            """,UUID.class,tenant,facilityId,code,in.name().trim(),in.departmentType().toUpperCase(java.util.Locale.ROOT));
        audit.record("department.created","department",id.toString(),AuditEventService.Outcome.SUCCESS,
            null,null,facilityId,Map.of("department_code",code));
        return department(facilityId,id);
    }

    @Transactional
    public void departmentStatus(UUID facilityId, UUID departmentId, String status) {
        require(facilityId,"department.manage"); UUID tenant=tenant(); String state=status(status);
        if(jdbc.update("update departments set status=?,updated_at=now() where tenant_id=? and facility_id=? and id=?",
            state,tenant,facilityId,departmentId)!=1) throw new IllegalArgumentException("Department not found");
        audit.record("department.status_changed","department",departmentId.toString(),
            AuditEventService.Outcome.SUCCESS,null,null,facilityId,Map.of("status",state));
    }

    @Transactional(readOnly = true)
    public List<ServicePoint> servicePoints(UUID facilityId, UUID departmentId) {
        require(facilityId,"service_point.read"); UUID tenant=tenant();
        return jdbc.query("""
            select id,facility_id,department_id,code,name,service_point_type,status from service_points
             where tenant_id=? and facility_id=? and department_id=? order by name
            """,(rs,n)->new ServicePoint(rs.getObject("id",UUID.class),rs.getObject("facility_id",UUID.class),
            rs.getObject("department_id",UUID.class),rs.getString("code"),rs.getString("name"),
            rs.getString("service_point_type"),rs.getString("status")),tenant,facilityId,departmentId);
    }

    @Transactional
    public ServicePoint createServicePoint(UUID facilityId, UUID departmentId, ServicePointInput in) {
        require(facilityId,"service_point.manage"); UUID tenant=tenant(); activeFacility(facilityId);
        String code=code(in.code());
        UUID id=jdbc.queryForObject("""
            insert into service_points(tenant_id,facility_id,department_id,code,name,service_point_type)
            values(?,?,?,?,?,?) returning id
            """,UUID.class,tenant,facilityId,departmentId,code,in.name().trim(),
            in.servicePointType().toUpperCase(java.util.Locale.ROOT));
        audit.record("service_point.created","service_point",id.toString(),AuditEventService.Outcome.SUCCESS,
            null,null,facilityId,Map.of("service_point_code",code,"department_id",departmentId.toString()));
        return servicePoint(facilityId,departmentId,id);
    }

    @Transactional
    public void servicePointStatus(UUID facilityId,UUID departmentId,UUID id,String status) {
        require(facilityId,"service_point.manage"); UUID tenant=tenant(); String state=status(status);
        if(jdbc.update("""
            update service_points set status=?,updated_at=now()
             where tenant_id=? and facility_id=? and department_id=? and id=?
            """,state,tenant,facilityId,departmentId,id)!=1) throw new IllegalArgumentException("Service point not found");
        audit.record("service_point.status_changed","service_point",id.toString(),AuditEventService.Outcome.SUCCESS,
            null,null,facilityId,Map.of("status",state));
    }

    @Transactional(readOnly = true)
    public List<Role> roles(UUID facilityId) {
        require(facilityId,"role.read"); UUID tenant=tenant();
        boolean organizationRoleManager = authorization.hasPermission(null, "role.manage");
        String sql = organizationRoleManager ? """
            select id,role_key,display_name,description,scope,is_system_template from tenant_roles
             where tenant_id=? and is_active=true order by scope,display_name
            """ : """
            select id,role_key,display_name,description,scope,is_system_template from tenant_roles
             where tenant_id=? and is_active=true and scope='FACILITY' order by display_name
            """;
        return jdbc.query(sql,(rs,n)->new Role(rs.getObject("id",UUID.class),rs.getString("role_key"),
            rs.getString("display_name"),rs.getString("description"),rs.getString("scope"),
            rs.getBoolean("is_system_template")),tenant);
    }

    @Transactional(readOnly = true)
    public List<Invitation> invitations(UUID facilityId) {
        require(facilityId,"membership.read"); UUID tenant=tenant();
        String sql=facilityId==null?"""
            select i.id,i.invited_email,i.status,i.expires_at,r.role_key,i.invited_facility_id
              from tenant_invitations i join tenant_roles r on r.tenant_id=i.tenant_id and r.id=i.invited_role_id
             where i.tenant_id=? order by i.created_at desc limit 200
            """:"""
            select i.id,i.invited_email,i.status,i.expires_at,r.role_key,i.invited_facility_id
              from tenant_invitations i join tenant_roles r on r.tenant_id=i.tenant_id and r.id=i.invited_role_id
             where i.tenant_id=? and i.invited_facility_id=? order by i.created_at desc limit 200
            """;
        org.springframework.jdbc.core.RowMapper<Invitation> mapper=(rs,n)->new Invitation(
            rs.getObject("id",UUID.class),rs.getString("invited_email"),rs.getString("status"),
            rs.getTimestamp("expires_at").toInstant(),rs.getString("role_key"),
            rs.getObject("invited_facility_id",UUID.class));
        return facilityId==null?jdbc.query(sql,mapper,tenant):jdbc.query(sql,mapper,tenant,facilityId);
    }

    @Transactional
    public InvitationService.IssuedInvitation invite(String email,UUID roleId,UUID facilityId) {
        tenant(); return invitations.create(email,roleId,facilityId);
    }
    @Transactional public void revokeInvitation(UUID id) { invitations.revoke(id); }

    @Transactional(readOnly = true)
    public List<Member> members(UUID facilityId) {
        require(facilityId, "membership.read");
        UUID tenant = tenant();
        boolean canManageOrganizationMemberships = authorization.hasPermission(null, "membership.manage");
        String scopeClause = facilityId == null ? "" : """
             and exists (
                 select 1 from facility_memberships facility_membership
                  where facility_membership.tenant_id = membership.tenant_id
                    and facility_membership.membership_id = membership.id
                    and facility_membership.facility_id = ?
             )
            """;
        String sql = """
            select membership.id, app_user.email, app_user.display_name,
                   membership.membership_status,
                   coalesce(string_agg(distinct role.display_name, ', '), '') as roles
              from tenant_memberships membership
              join app_users app_user on app_user.id = membership.user_id
              left join membership_role_assignments assignment
                on assignment.tenant_id = membership.tenant_id
               and assignment.membership_id = membership.id
               and assignment.revoked_at is null
              left join tenant_roles role
                on role.tenant_id = assignment.tenant_id and role.id = assignment.role_id
             where membership.tenant_id = ?
            """ + scopeClause + """
             group by membership.id, app_user.email, app_user.display_name, membership.membership_status
             order by app_user.email
             limit 500
            """;
        org.springframework.jdbc.core.RowMapper<Member> mapper = (rs, n) -> new Member(
            rs.getObject("id", UUID.class), rs.getString("email"), rs.getString("display_name"),
            rs.getString("membership_status"), rs.getString("roles"), canManageOrganizationMemberships);
        return facilityId == null ? jdbc.query(sql, mapper, tenant)
            : jdbc.query(sql, mapper, tenant, facilityId);
    }

    @Transactional
    public void membershipStatus(UUID membershipId, String requestedStatus) {
        require(null, "membership.manage");
        UUID tenant = tenant();
        String next = requestedStatus == null ? "" : requestedStatus.trim().toUpperCase(java.util.Locale.ROOT);
        if (!List.of("ACTIVE", "SUSPENDED").contains(next)) {
            throw new IllegalArgumentException("Membership status must be ACTIVE or SUSPENDED");
        }
        var authentication = org.springframework.security.core.context.SecurityContextHolder
                .getContext().getAuthentication();
        if (!(authentication instanceof org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken jwtAuth)) {
            throw new SecurityException("Authenticated OIDC identity required");
        }
        var jwt = jwtAuth.getToken();
        String issuer = jwt.getIssuer() == null ? null : jwt.getIssuer().toString();
        String subject = jwt.getSubject();
        // Serialize organization membership administration so two concurrent owner
        // suspensions cannot both pass the final-owner check.
        jdbc.queryForObject("select id from organizations where id = ? for update", UUID.class, tenant);
        String currentStatus = jdbc.queryForObject("""
            select membership_status from tenant_memberships where tenant_id = ? and id = ? for update
            """, String.class, tenant, membershipId);
        if (!List.of("ACTIVE", "SUSPENDED").contains(currentStatus)) {
            throw new IllegalArgumentException("Only active or suspended memberships can be managed");
        }
        UUID targetUser = jdbc.queryForObject("""
            select user_id from tenant_memberships where tenant_id = ? and id = ?
            """, UUID.class, tenant, membershipId);
        UUID actorUser = jdbc.queryForObject("""
            select id from app_users where identity_issuer = ? and identity_subject = ? and status = 'ACTIVE'
            """, UUID.class, issuer, subject);
        if (targetUser.equals(actorUser)) {
            throw new IllegalArgumentException("You cannot suspend or change your own membership");
        }
        if ("SUSPENDED".equals(next)) {
            Boolean isLastOwner = jdbc.queryForObject("""
                select not exists (
                    select 1
                      from membership_role_assignments assignment
                      join tenant_memberships membership
                        on membership.tenant_id = assignment.tenant_id and membership.id = assignment.membership_id
                      join tenant_roles role
                        on role.tenant_id = assignment.tenant_id and role.id = assignment.role_id
                      join app_users app_user on app_user.id = membership.user_id
                     where assignment.tenant_id = ?
                       and assignment.membership_id <> ?
                       and assignment.facility_id is null
                       and assignment.revoked_at is null
                       and membership.membership_status = 'ACTIVE'
                       and app_user.status = 'ACTIVE'
                       and role.is_active = true
                       and upper(role.role_key) = 'ORGANIZATION_OWNER'
                )
                """, Boolean.class, tenant, membershipId);
            Boolean targetIsOwner = jdbc.queryForObject("""
                select exists (
                    select 1 from membership_role_assignments assignment
                    join tenant_roles role on role.tenant_id = assignment.tenant_id and role.id = assignment.role_id
                    where assignment.tenant_id = ? and assignment.membership_id = ?
                      and assignment.facility_id is null and assignment.revoked_at is null
                      and role.is_active = true
                      and upper(role.role_key) = 'ORGANIZATION_OWNER'
                )
                """, Boolean.class, tenant, membershipId);
            if (Boolean.TRUE.equals(isLastOwner) && Boolean.TRUE.equals(targetIsOwner)) {
                throw new IllegalStateException("The organization must retain at least one active owner");
            }
        }
        if (jdbc.update("""
            update tenant_memberships set membership_status = ?
             where tenant_id = ? and id = ?
            """, next, tenant, membershipId) != 1) {
            throw new IllegalArgumentException("Membership not found");
        }
        audit.record("membership.status_changed", "tenant_membership", membershipId.toString(),
                AuditEventService.Outcome.SUCCESS, null, null, null, Map.of("membership_status", next));
    }

    private Facility facility(UUID id) {
        UUID t=tenant();
        return jdbc.queryForObject("""
            select id,code,name,facility_type,status,address_line,district,province,phone,email
              from facilities where tenant_id=? and id=?
            """,(rs,n)->new Facility(rs.getObject("id",UUID.class),rs.getString("code"),rs.getString("name"),
            rs.getString("facility_type"),rs.getString("status"),rs.getString("address_line"),
            rs.getString("district"),rs.getString("province"),rs.getString("phone"),rs.getString("email")),t,id);
    }
    private Department department(UUID facility,UUID id) {
        UUID t=tenant();
        return jdbc.queryForObject("""
            select id,facility_id,code,name,department_type,status from departments
             where tenant_id=? and facility_id=? and id=?
            """,(rs,n)->new Department(rs.getObject("id",UUID.class),rs.getObject("facility_id",UUID.class),
            rs.getString("code"),rs.getString("name"),rs.getString("department_type"),rs.getString("status")),t,facility,id);
    }
    private ServicePoint servicePoint(UUID facility,UUID department,UUID id) {
        UUID t=tenant();
        return jdbc.queryForObject("""
            select id,facility_id,department_id,code,name,service_point_type,status from service_points
             where tenant_id=? and facility_id=? and department_id=? and id=?
            """,(rs,n)->new ServicePoint(rs.getObject("id",UUID.class),rs.getObject("facility_id",UUID.class),
            rs.getObject("department_id",UUID.class),rs.getString("code"),rs.getString("name"),
            rs.getString("service_point_type"),rs.getString("status")),t,facility,department,id);
    }
    private void activeFacility(UUID id) {
        Boolean active=jdbc.queryForObject("select exists(select 1 from facilities where tenant_id=? and id=? and status='ACTIVE')",
            Boolean.class,tenant(),id);
        if(!Boolean.TRUE.equals(active)) throw new IllegalArgumentException("Active facility required");
    }
    private void require(UUID facility,String permission) {
        if(!authorization.hasPermission(facility,permission)) throw new SecurityException("Missing permission: "+permission);
    }
    private UUID tenant() {
        UUID id=TenantContext.getTenantId(); if(id==null) throw new IllegalStateException("Tenant context required"); return id;
    }
    private String code(String s) {
        if(!StringUtils.hasText(s)||!s.trim().matches("^[A-Za-z0-9_-]{2,40}$"))
            throw new IllegalArgumentException("Code must contain 2–40 letters, numbers, _ or -");
        return s.trim().toUpperCase(java.util.Locale.ROOT);
    }
    private String status(String s) {
        if(s==null||!List.of("ACTIVE","INACTIVE").contains(s.trim().toUpperCase(java.util.Locale.ROOT)))
            throw new IllegalArgumentException("Status must be ACTIVE or INACTIVE");
        return s.trim().toUpperCase(java.util.Locale.ROOT);
    }
    private String clean(String s){return StringUtils.hasText(s)?s.trim():null;}
    private String email(String s){
        if(!StringUtils.hasText(s))return null; String v=s.trim().toLowerCase(java.util.Locale.ROOT);
        if(!v.matches("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$"))throw new IllegalArgumentException("Invalid email");return v;
    }

    public record OrganizationProfile(UUID id,String legalName,String displayName,String countryCode,String status,
        String registrationNumber,String taxIdentificationNumber,String contactEmail,String contactPhone){}
    public record FacilityInput(String code,String name,String facilityType,String addressLine,String district,String province,String phone,String email){}
    public record Facility(UUID id,String code,String name,String facilityType,String status,String addressLine,String district,String province,String phone,String email){}
    public record DepartmentInput(String code,String name,String departmentType){}
    public record Department(UUID id,UUID facilityId,String code,String name,String departmentType,String status){}
    public record ServicePointInput(String code,String name,String servicePointType){}
    public record ServicePoint(UUID id,UUID facilityId,UUID departmentId,String code,String name,String servicePointType,String status){}
    public record Role(UUID id,String roleKey,String displayName,String description,String scope,boolean systemTemplate){}
    public record Invitation(UUID id,String email,String status,java.time.Instant expiresAt,String roleKey,UUID facilityId){}
    public record Member(UUID id,String email,String displayName,String membershipStatus,String roles,boolean canManageMemberships){}
}
