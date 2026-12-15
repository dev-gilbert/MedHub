package rw.medhub.platform.identity;

import java.util.List;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/identity")
public class IdentityOrganizationController {
    private final IdentityOrganizationService organizations;

    public IdentityOrganizationController(IdentityOrganizationService organizations) {
        this.organizations = organizations;
    }

    @GetMapping("/organizations")
    public List<IdentityOrganizationService.OrganizationOption> organizations(
            @AuthenticationPrincipal Jwt jwt) {
        return organizations.listForIdentity(jwt);
    }
}
