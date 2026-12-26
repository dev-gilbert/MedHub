package rw.medhub.platform.invitation;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Scheduling is enabled only in the isolated non-web worker profile. */
@Configuration
@Profile("worker")
@EnableScheduling
public class InvitationWorkerSchedulingConfiguration {
}
