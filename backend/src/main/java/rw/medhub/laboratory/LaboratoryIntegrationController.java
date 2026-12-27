package rw.medhub.laboratory;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/facilities/{facilityId}/laboratory/integrations")
public class LaboratoryIntegrationController {
    private final LaboratoryIntegrationService service;
    public LaboratoryIntegrationController(LaboratoryIntegrationService service) { this.service=service; }

    @PostMapping("/adapters") @ResponseStatus(HttpStatus.CREATED)
    public Map<String,UUID> register(@PathVariable UUID facilityId,@Valid @RequestBody AdapterRequest request) {
        return Map.of("id",service.registerAdapter(facilityId,request.code(),request.displayName()));
    }

    @PostMapping("/adapters/{adapterId}/mappings") @ResponseStatus(HttpStatus.CREATED)
    public Map<String,UUID> map(@PathVariable UUID facilityId,@PathVariable UUID adapterId,
        @Valid @RequestBody MappingRequest request) {
        return Map.of("id",service.mapCode(facilityId,adapterId,request.externalTestCode(),request.catalogVersionId()));
    }

    @PostMapping("/messages") @ResponseStatus(HttpStatus.ACCEPTED)
    public Map<String,UUID> ingest(@PathVariable UUID facilityId,@Valid @RequestBody AnalyzerMessageRequest request) {
        return Map.of("id",service.ingest(facilityId,new LaboratoryIntegrationService.AnalyzerMessage(
            request.adapterId(),request.externalMessageId(),request.specimenReference(),request.externalTestCode(),
            request.resultValue(),request.resultUnit(),request.observedAt())));
    }

    @GetMapping("/review-queue")
    public List<Map<String,Object>> reviewQueue(@PathVariable UUID facilityId) {
        return service.reviewQueue(facilityId);
    }

    @PostMapping("/messages/{messageId}/decision") @ResponseStatus(HttpStatus.NO_CONTENT)
    public void decide(@PathVariable UUID facilityId,@PathVariable UUID messageId,@Valid @RequestBody DecisionRequest request) {
        service.decide(facilityId,messageId,request.accept(),request.note());
    }

    public record AdapterRequest(@NotBlank @Size(max=80) String code,@NotBlank @Size(max=180) String displayName) {}
    public record MappingRequest(@NotBlank @Size(max=100) String externalTestCode,@NotNull UUID catalogVersionId) {}
    public record AnalyzerMessageRequest(@NotNull UUID adapterId,@NotBlank @Size(max=160) String externalMessageId,
        @NotBlank @Size(max=160) String specimenReference,@NotBlank @Size(max=100) String externalTestCode,
        @NotBlank @Size(max=4000) String resultValue,@Size(max=40) String resultUnit,
        java.time.OffsetDateTime observedAt) {}
    public record DecisionRequest(boolean accept,@NotBlank @Size(max=4000) String note) {}
}
