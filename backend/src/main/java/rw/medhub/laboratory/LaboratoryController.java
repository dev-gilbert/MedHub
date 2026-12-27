package rw.medhub.laboratory;

import java.util.*;
import java.time.LocalDate;
import java.math.BigDecimal;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/facilities/{facilityId}/laboratory")
public class LaboratoryController {
    private final LaboratoryService lab;
    public LaboratoryController(LaboratoryService lab) { this.lab=lab; }

    @GetMapping("/metrics/turnaround")
    public Map<String,Object> turnaround(@PathVariable UUID facilityId,
        @RequestParam(required=false) LocalDate from,@RequestParam(required=false) LocalDate to) {
        LocalDate end=to==null?LocalDate.now():to;
        LocalDate start=from==null?end.minusDays(30):from;
        return lab.turnaroundMetrics(facilityId,start,end);
    }
    @GetMapping("/catalog/services")
    public List<Map<String,Object>> catalogServices(@PathVariable UUID facilityId) {
        return lab.catalogServices(facilityId);
    }
    @GetMapping("/catalog")
    public List<Map<String,Object>> catalog(@PathVariable UUID facilityId) {
        return lab.catalog(facilityId);
    }
    @PostMapping("/catalog") @ResponseStatus(HttpStatus.CREATED)
    public Map<String,UUID> createCatalogVersion(@PathVariable UUID facilityId,@Valid @RequestBody CatalogVersionRequest r) {
        return Map.of("id",lab.createCatalogVersion(facilityId,new LaboratoryService.CatalogVersionInput(
            r.serviceId(),r.serviceVersionId(),r.testCode(),r.displayName(),r.specimenType(),r.resultType(),r.unit(),
            r.referenceRangeText(),r.referenceLow(),r.referenceHigh(),r.criticalLow(),r.criticalHigh(),
            r.effectiveFrom(),r.effectiveTo())));
    }
    @GetMapping("/catalog/{id}/reference-intervals")
    public List<Map<String,Object>> referenceIntervals(@PathVariable UUID facilityId,@PathVariable UUID id) {
        return lab.referenceIntervals(facilityId,id);
    }
    @PostMapping("/catalog/{id}/reference-intervals") @ResponseStatus(HttpStatus.CREATED)
    public Map<String,UUID> addReferenceInterval(@PathVariable UUID facilityId,@PathVariable UUID id,
        @Valid @RequestBody ReferenceIntervalRequest r) {
        return Map.of("id",lab.addReferenceInterval(facilityId,id,new LaboratoryService.ReferenceIntervalInput(
            r.sexCode(),r.ageMinDays(),r.ageMaxDays(),r.unit(),r.referenceRangeText(),r.referenceLow(),
            r.referenceHigh(),r.criticalLow(),r.criticalHigh())));
    }
    @GetMapping("/catalog/{id}/unit-conversions")
    public List<Map<String,Object>> unitConversions(@PathVariable UUID facilityId,@PathVariable UUID id) {
        return lab.unitConversions(facilityId,id);
    }
    @PostMapping("/catalog/{id}/unit-conversions") @ResponseStatus(HttpStatus.CREATED)
    public Map<String,UUID> createUnitConversion(@PathVariable UUID facilityId,@PathVariable UUID id,
        @Valid @RequestBody UnitConversionRequest r) {
        return Map.of("id",lab.createUnitConversion(facilityId,id,new LaboratoryService.UnitConversionInput(
            r.fromUnit(),r.toUnit(),r.multiplier(),r.offsetValue())));
    }
    @PostMapping("/unit-conversions/{id}/approve") @ResponseStatus(HttpStatus.NO_CONTENT)
    public void approveUnitConversion(@PathVariable UUID facilityId,@PathVariable UUID id,
        @Valid @RequestBody Acknowledgement r) {
        lab.approveUnitConversion(facilityId,id,r.note());
    }
    @GetMapping("/panels")
    public List<Map<String,Object>> panels(@PathVariable UUID facilityId) {
        return lab.panels(facilityId);
    }
    @PostMapping("/panels") @ResponseStatus(HttpStatus.CREATED)
    public Map<String,UUID> createPanel(@PathVariable UUID facilityId,@Valid @RequestBody PanelRequest r) {
        return Map.of("id",lab.createPanel(facilityId,r.panelCode(),r.displayName()));
    }
    @PostMapping("/panels/{id}/items") @ResponseStatus(HttpStatus.CREATED)
    public Map<String,UUID> addPanelItem(@PathVariable UUID facilityId,@PathVariable UUID id,
        @Valid @RequestBody PanelItemRequest r) {
        return Map.of("id",lab.addPanelItem(facilityId,id,r.catalogVersionId(),r.displayOrder(),r.required()));
    }
    @PostMapping("/panels/{id}/approve") @ResponseStatus(HttpStatus.NO_CONTENT)
    public void approvePanel(@PathVariable UUID facilityId,@PathVariable UUID id,
        @Valid @RequestBody Acknowledgement r) {
        lab.approvePanel(facilityId,id,r.note());
    }
    @PostMapping("/catalog/{id}/approve") @ResponseStatus(HttpStatus.NO_CONTENT)
    public void approveCatalogVersion(@PathVariable UUID facilityId,@PathVariable UUID id,@Valid @RequestBody Acknowledgement r) {
        lab.approveCatalogVersion(facilityId,id,r.note());
    }
    @PostMapping("/catalog/{id}/retire") @ResponseStatus(HttpStatus.NO_CONTENT)
    public void retireCatalogVersion(@PathVariable UUID facilityId,@PathVariable UUID id,@Valid @RequestBody Acknowledgement r) {
        lab.retireCatalogVersion(facilityId,id,r.note());
    }
    @GetMapping("/worklist")
    public List<Map<String,Object>> worklist(@PathVariable UUID facilityId) {
        return lab.worklist(facilityId);
    }
    @GetMapping("/critical-notifications")
    public List<Map<String,Object>> criticalNotifications(@PathVariable UUID facilityId) {
        return lab.criticalNotifications(facilityId);
    }
    @PostMapping("/critical-notifications/{id}/acknowledge") @ResponseStatus(HttpStatus.NO_CONTENT)
    public void acknowledgeCritical(@PathVariable UUID facilityId,@PathVariable UUID id,@Valid @RequestBody Acknowledgement r) {
        lab.acknowledgeCritical(facilityId,id,r.note());
    }
    @PostMapping("/cases") @ResponseStatus(HttpStatus.CREATED)
    public Map<String,UUID> register(@PathVariable UUID facilityId,@Valid @RequestBody OrderRequest r) {
        return Map.of("id",lab.register(facilityId,r.orderId()));
    }
    @PostMapping("/cases/{id}/specimen") @ResponseStatus(HttpStatus.NO_CONTENT)
    public void specimen(@PathVariable UUID facilityId,@PathVariable UUID id,@Valid @RequestBody SpecimenRequest r) {
        lab.specimen(facilityId,id,r.action(),r.detail());
    }
    @PutMapping("/cases/{id}/draft") @ResponseStatus(HttpStatus.NO_CONTENT)
    public void draft(@PathVariable UUID facilityId,@PathVariable UUID id,@Valid @RequestBody DraftRequest r) {
        lab.draft(facilityId,id,r.resultText(),r.numericValue(),r.unit(),r.criticalFlag(),r.criticalReason());
    }
    @PostMapping("/cases/{id}/verify") @ResponseStatus(HttpStatus.CREATED)
    public Map<String,UUID> verify(@PathVariable UUID facilityId,@PathVariable UUID id) {
        return Map.of("id",lab.verify(facilityId,id));
    }
    @GetMapping("/cases/{id}/results")
    public List<Map<String,Object>> results(@PathVariable UUID facilityId,@PathVariable UUID id) {
        return lab.results(facilityId,id);
    }
    public record CatalogVersionRequest(@NotNull UUID serviceId,@NotNull UUID serviceVersionId,
        @NotBlank @Size(max=80) String testCode,@NotBlank @Size(max=200) String displayName,
        @NotBlank @Size(max=80) String specimenType,@NotBlank @Size(max=20) String resultType,
        @Size(max=40) String unit,@Size(max=1000) String referenceRangeText,
        @Digits(integer=12,fraction=4) BigDecimal referenceLow,
        @Digits(integer=12,fraction=4) BigDecimal referenceHigh,
        @Digits(integer=12,fraction=4) BigDecimal criticalLow,
        @Digits(integer=12,fraction=4) BigDecimal criticalHigh,
        LocalDate effectiveFrom,LocalDate effectiveTo) {}
    public record ReferenceIntervalRequest(@NotBlank @Size(max=12) String sexCode,
        @Min(0) Integer ageMinDays,@Min(1) Integer ageMaxDays,@NotBlank @Size(max=40) String unit,
        @Size(max=1000) String referenceRangeText,
        @Digits(integer=12,fraction=4) BigDecimal referenceLow,
        @Digits(integer=12,fraction=4) BigDecimal referenceHigh,
        @Digits(integer=12,fraction=4) BigDecimal criticalLow,
        @Digits(integer=12,fraction=4) BigDecimal criticalHigh) {}
    public record UnitConversionRequest(@NotBlank @Size(max=40) String fromUnit,
        @NotBlank @Size(max=40) String toUnit,@NotNull @DecimalMin(value="0.000000000001") @Digits(integer=12,fraction=12) BigDecimal multiplier,
        @Digits(integer=12,fraction=12) BigDecimal offsetValue) {}
    public record PanelRequest(@NotBlank @Size(max=80) String panelCode,@NotBlank @Size(max=180) String displayName) {}
    public record PanelItemRequest(@NotNull UUID catalogVersionId,@Min(1) int displayOrder,boolean required) {}
    public record OrderRequest(@NotNull UUID orderId) {}
    public record SpecimenRequest(@NotBlank String action,@Size(max=500) String detail) {}
    public record DraftRequest(@Size(max=20000) String resultText,
        @Digits(integer=12,fraction=4) BigDecimal numericValue,@Size(max=40) String unit,
        boolean criticalFlag,@Size(max=4000) String criticalReason) {}
    public record Acknowledgement(@NotBlank @Size(max=4000) String note) {}
    @PutMapping("/cases/{id}/amendment") @ResponseStatus(HttpStatus.NO_CONTENT)
    public void amendment(@PathVariable UUID facilityId,@PathVariable UUID id,@Valid @RequestBody AmendmentRequest r) {
        lab.amendmentDraft(facilityId,id,r.resultText(),r.reason(),r.numericValue(),r.unit(),r.criticalFlag(),r.criticalReason());
    }
    @PostMapping("/cases/{id}/amendment/verify") @ResponseStatus(HttpStatus.CREATED)
    public Map<String,UUID> verifyAmendment(@PathVariable UUID facilityId,@PathVariable UUID id) {
        return Map.of("id",lab.verifyAmendment(facilityId,id));
    }
    public record AmendmentRequest(@Size(max=20000) String resultText,@NotBlank @Size(max=4000) String reason,
        @Digits(integer=12,fraction=4) BigDecimal numericValue,@Size(max=40) String unit,
        boolean criticalFlag,@Size(max=4000) String criticalReason) {}
}
