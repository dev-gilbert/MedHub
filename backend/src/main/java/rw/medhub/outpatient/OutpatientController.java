package rw.medhub.outpatient;

import java.math.BigDecimal;
import java.time.*;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/facilities/{facilityId}/outpatient")
public class OutpatientController {
    private final OutpatientWorkflowService workflows;
    public OutpatientController(OutpatientWorkflowService workflows) { this.workflows=workflows; }

    @GetMapping("/catalog")
    public List<Map<String,Object>> catalog(@PathVariable UUID facilityId) { return workflows.catalog(facilityId); }
    @PostMapping("/catalog")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String,UUID> createCatalog(@PathVariable UUID facilityId,@Valid @RequestBody CatalogRequest r) {
        return Map.of("id",workflows.saveCatalogItem(facilityId,r.toInput()));
    }
    @PatchMapping("/catalog/{serviceId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void updateCatalog(@PathVariable UUID facilityId,@PathVariable UUID serviceId,@Valid @RequestBody CatalogRequest r) {
        workflows.updateCatalogItem(facilityId,serviceId,r.toInput());
    }
    @PatchMapping("/catalog/{serviceId}/status")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void catalogStatus(@PathVariable UUID facilityId,@PathVariable UUID serviceId,@Valid @RequestBody StatusReasonRequest r) {
        workflows.setCatalogStatus(facilityId,serviceId,r.status(),r.reason());
    }
    @GetMapping("/billing-policy")
    public Map<String,Object> billingPolicy(@PathVariable UUID facilityId) { return workflows.billingPolicy(facilityId); }
    @PutMapping("/billing-policy")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void billingPolicy(@PathVariable UUID facilityId,@Valid @RequestBody BillingPolicyRequest r) {
        workflows.setBillingPolicy(facilityId,new OutpatientWorkflowService.BillingPolicyInput(
            r.defaultPolicy(),r.allowPostpaidOverride(),r.requirePaymentBeforeService(),r.currency()));
    }

    @GetMapping("/schedules")
    public List<Map<String,Object>> schedules(@PathVariable UUID facilityId) { return workflows.schedules(facilityId); }
    @PostMapping("/schedules")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String,UUID> createSchedule(@PathVariable UUID facilityId,@Valid @RequestBody ScheduleRequest r) {
        return Map.of("id",workflows.createSchedule(facilityId,r.toInput()));
    }

    @GetMapping("/availability")
    public List<Map<String,Object>> availability(@PathVariable UUID facilityId,@RequestParam UUID scheduleId,
      @RequestParam LocalDate date) {
        return workflows.availability(facilityId,scheduleId,date);
    }
    @GetMapping("/appointments")
    public List<Map<String,Object>> appointments(@PathVariable UUID facilityId,
      @RequestParam OffsetDateTime from,@RequestParam OffsetDateTime to) {
        return workflows.appointments(facilityId,from,to);
    }
    @PostMapping("/appointments")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String,UUID> book(@PathVariable UUID facilityId,@Valid @RequestBody AppointmentRequest r) {
        return Map.of("id",workflows.bookAppointment(facilityId,r.toInput()));
    }
    @PutMapping("/appointments/{appointmentId}/reschedule")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void reschedule(@PathVariable UUID facilityId,@PathVariable UUID appointmentId,@Valid @RequestBody RescheduleRequest r) {
        workflows.rescheduleAppointment(facilityId,appointmentId,new OutpatientWorkflowService.RescheduleInput(
          r.departmentId(),r.servicePointId(),r.providerUserId(),r.scheduleId(),r.startsAt(),r.endsAt(),r.reason()));
    }
    @PostMapping("/walk-ins")
    @ResponseStatus(HttpStatus.CREATED)
    public OutpatientWorkflowService.CheckInResult walkIn(@PathVariable UUID facilityId,@Valid @RequestBody WalkInRequest r) {
        return workflows.createWalkIn(facilityId,new OutpatientWorkflowService.WalkInInput(
            r.patientId(),r.departmentId(),r.servicePointId(),r.reason()));
    }
    @PatchMapping("/appointments/{appointmentId}")
    public OutpatientWorkflowService.CheckInResult appointmentTransition(@PathVariable UUID facilityId,
      @PathVariable UUID appointmentId,@Valid @RequestBody StatusReasonRequest r) {
        return workflows.transitionAppointment(facilityId,appointmentId,
            new OutpatientWorkflowService.AppointmentTransition(r.status(),r.reason()));
    }

    @GetMapping("/queue/{servicePointId}")
    public List<Map<String,Object>> queue(@PathVariable UUID facilityId,@PathVariable UUID servicePointId) {
        return workflows.queue(facilityId,servicePointId);
    }
    @PatchMapping("/queue/{ticketId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void queueTransition(@PathVariable UUID facilityId,@PathVariable UUID ticketId,@Valid @RequestBody StatusReasonRequest r) {
        workflows.transitionQueue(facilityId,ticketId,new OutpatientWorkflowService.QueueTransition(r.status(),r.reason()));
    }

    @GetMapping("/triage/protocols")
    public List<Map<String,Object>> triageProtocols(@PathVariable UUID facilityId) {
        return workflows.triageProtocols(facilityId);
    }
    @PostMapping("/triage/protocols")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String,UUID> createTriageProtocol(@PathVariable UUID facilityId,@Valid @RequestBody TriageProtocolRequest r) {
        return Map.of("id",workflows.createTriageProtocol(facilityId,new OutpatientWorkflowService.TriageProtocolInput(
          r.protocolCode(),r.protocolVersion(),r.displayName(),r.acuityCodes(),r.effectiveFrom(),r.effectiveUntil(),r.changeReason())));
    }
    @PostMapping("/triage/protocols/{protocolId}/approve")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void approveTriageProtocol(@PathVariable UUID facilityId,@PathVariable UUID protocolId) {
        workflows.approveTriageProtocol(facilityId,protocolId);
    }
    @PostMapping("/triage/protocols/{protocolId}/retire")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void retireTriageProtocol(@PathVariable UUID facilityId,@PathVariable UUID protocolId,@Valid @RequestBody TriageProtocolRetirementRequest r) {
        workflows.retireTriageProtocol(facilityId,protocolId,r.reason());
    }

    @GetMapping("/triage")
    public List<Map<String,Object>> triageObservations(@PathVariable UUID facilityId,
      @RequestParam(required=false) UUID patientId) {
        return workflows.triageObservations(facilityId,patientId);
    }

    @PostMapping("/triage/{observationId}/acknowledge")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void acknowledgeTriageHandoff(@PathVariable UUID facilityId,@PathVariable UUID observationId) {
        workflows.acknowledgeTriageHandoff(facilityId,observationId);
    }

    @PostMapping("/triage")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String,UUID> triage(@PathVariable UUID facilityId,@Valid @RequestBody TriageRequest r) {
        return Map.of("id",workflows.recordTriage(facilityId,r.toInput()));
    }

    @GetMapping("/encounters")
    public List<Map<String,Object>> encounters(@PathVariable UUID facilityId,@RequestParam(required=false) UUID patientId) {
        return workflows.encounters(facilityId,patientId);
    }
    @PostMapping("/encounters")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String,UUID> openEncounter(@PathVariable UUID facilityId,@Valid @RequestBody EncounterRequest r) {
        return Map.of("id",workflows.openEncounter(facilityId,r.toInput()));
    }
    @PatchMapping("/encounters/{encounterId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void encounterTransition(@PathVariable UUID facilityId,@PathVariable UUID encounterId,@Valid @RequestBody StatusReasonRequest r) {
        workflows.transitionEncounter(facilityId,encounterId,new OutpatientWorkflowService.EncounterTransition(r.status(),r.reason()));
    }
    @GetMapping("/encounters/{encounterId}/notes")
    public List<Map<String,Object>> notes(@PathVariable UUID facilityId,@PathVariable UUID encounterId) {
        return workflows.notes(facilityId,encounterId);
    }
    @GetMapping("/encounters/{encounterId}/diagnoses")
    public List<Map<String,Object>> diagnoses(@PathVariable UUID facilityId,@PathVariable UUID encounterId) {
        return workflows.diagnoses(facilityId,encounterId);
    }

    @PostMapping("/encounters/{encounterId}/notes")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String,UUID> note(@PathVariable UUID facilityId,@PathVariable UUID encounterId,@Valid @RequestBody NoteRequest r) {
        return Map.of("id",workflows.saveNote(facilityId,encounterId,r.toInput()));
    }
    @PostMapping("/encounters/{encounterId}/notes/{noteId}/sign")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void signNote(@PathVariable UUID facilityId,@PathVariable UUID encounterId,@PathVariable UUID noteId) {
        workflows.signNote(facilityId,encounterId,noteId);
    }
    @PostMapping("/encounters/{encounterId}/diagnoses")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String,UUID> diagnosis(@PathVariable UUID facilityId,@PathVariable UUID encounterId,@Valid @RequestBody DiagnosisRequest r) {
        return Map.of("id",workflows.addDiagnosis(facilityId,encounterId,r.toInput()));
    }

    @GetMapping("/orders")
    public List<Map<String,Object>> orders(@PathVariable UUID facilityId,@RequestParam(required=false) UUID encounterId) {
        return workflows.orders(facilityId,encounterId);
    }
    @PostMapping("/encounters/{encounterId}/orders")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String,UUID> order(@PathVariable UUID facilityId,@PathVariable UUID encounterId,@Valid @RequestBody OrderRequest r) {
        return Map.of("id",workflows.createOrder(facilityId,encounterId,r.toInput()));
    }
    @PatchMapping("/orders/{orderId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void orderTransition(@PathVariable UUID facilityId,@PathVariable UUID orderId,@Valid @RequestBody StatusReasonRequest r) {
        workflows.transitionOrder(facilityId,orderId,new OutpatientWorkflowService.OrderTransition(r.status(),r.reason()));
    }

    @GetMapping("/invoices")
    public List<Map<String,Object>> invoices(@PathVariable UUID facilityId,@RequestParam(required=false) UUID patientId) {
        return workflows.invoices(facilityId,patientId);
    }
    @PostMapping("/invoices")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String,UUID> invoice(@PathVariable UUID facilityId,@Valid @RequestBody InvoiceRequest r) {
        return Map.of("id",workflows.createInvoice(facilityId,r.toInput()));
    }
    @GetMapping("/invoices/{invoiceId}/lines")
    public List<Map<String,Object>> invoiceLines(@PathVariable UUID facilityId,@PathVariable UUID invoiceId) {
        return workflows.invoiceLines(facilityId,invoiceId);
    }
    @PostMapping("/invoices/{invoiceId}/issue")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void issueInvoice(@PathVariable UUID facilityId,@PathVariable UUID invoiceId) {
        workflows.issueInvoice(facilityId,invoiceId);
    }
    @PostMapping("/invoices/{invoiceId}/void")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void voidInvoice(@PathVariable UUID facilityId,@PathVariable UUID invoiceId,
      @Valid @RequestBody InvoiceVoidRequest r) {
        workflows.voidInvoice(facilityId,invoiceId,r.reason());
    }
    @GetMapping("/invoices/{invoiceId}/payments")
    public List<Map<String,Object>> invoicePayments(@PathVariable UUID facilityId,@PathVariable UUID invoiceId) {
        return workflows.invoicePayments(facilityId,invoiceId);
    }
    @PostMapping("/invoices/{invoiceId}/payments")
    @ResponseStatus(HttpStatus.CREATED)
    public OutpatientWorkflowService.PaymentResult payment(@PathVariable UUID facilityId,@PathVariable UUID invoiceId,
      @Valid @RequestBody PaymentRequest r) {
        return workflows.collectPayment(facilityId,invoiceId,r.toInput());
    }
    @GetMapping("/payments/{paymentId}/refunds")
    public List<Map<String,Object>> paymentRefunds(@PathVariable UUID facilityId,@PathVariable UUID paymentId) {
        return workflows.paymentRefunds(facilityId,paymentId);
    }
    @PostMapping("/payments/{paymentId}/refunds")
    @ResponseStatus(HttpStatus.CREATED)
    public OutpatientWorkflowService.RefundResult refund(@PathVariable UUID facilityId,@PathVariable UUID paymentId,
      @Valid @RequestBody RefundRequest r) {
        return workflows.refundPayment(facilityId,paymentId,new OutpatientWorkflowService.RefundInput(
          r.amount(),r.currency(),r.reason(),r.externalReference(),r.idempotencyKey()));
    }
    @GetMapping("/refunds/{refundId}/receipt")
    public Map<String,Object> refundReceipt(@PathVariable UUID facilityId,@PathVariable UUID refundId) {
        return workflows.refundReceipt(facilityId,refundId);
    }
    @PostMapping("/payments/{paymentId}/reverse")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void reversePayment(@PathVariable UUID facilityId,@PathVariable UUID paymentId,@Valid @RequestBody PaymentReversalRequest r) {
        workflows.reversePayment(facilityId,paymentId,new OutpatientWorkflowService.PaymentReversal(r.status(),r.reason()));
    }
    @GetMapping("/payments/{paymentId}/receipt")
    public Map<String,Object> receipt(@PathVariable UUID facilityId,@PathVariable UUID paymentId) {
        return workflows.receipt(facilityId,paymentId);
    }
    @GetMapping("/reconciliation")
    public Map<String,Object> reconciliation(@PathVariable UUID facilityId,@RequestParam OffsetDateTime from,@RequestParam OffsetDateTime to) {
        return workflows.reconciliation(facilityId,from,to);
    }

    @GetMapping("/follow-ups")
    public List<Map<String,Object>> followUps(@PathVariable UUID facilityId,@RequestParam(required=false) String status) {
        return workflows.followUps(facilityId,status);
    }
    @PostMapping("/follow-ups")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String,UUID> followUp(@PathVariable UUID facilityId,@Valid @RequestBody FollowUpRequest r) {
        return Map.of("id",workflows.createFollowUp(facilityId,r.toInput()));
    }
    @PatchMapping("/follow-ups/{taskId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void followUpTransition(@PathVariable UUID facilityId,@PathVariable UUID taskId,@Valid @RequestBody FollowUpTransitionRequest r) {
        workflows.transitionFollowUp(facilityId,taskId,new OutpatientWorkflowService.FollowUpTransition(r.status(),r.note()));
    }
    @PostMapping("/follow-ups/mark-overdue")
    public Map<String,Integer> markOverdue(@PathVariable UUID facilityId) {
        return Map.of("updated",workflows.markOverdueFollowUps(facilityId));
    }
    @GetMapping("/reports/operational")
    public Map<String,Object> operationalReport(@PathVariable UUID facilityId,@RequestParam OffsetDateTime from,@RequestParam OffsetDateTime to) {
        return workflows.operationalReport(facilityId,from,to);
    }

    public record CatalogRequest(@NotBlank @Size(max=60) String serviceCode,@NotBlank @Size(max=180) String displayName,
      @Size(max=4000) String description,@NotBlank String category,@NotNull @DecimalMin("0.00") BigDecimal defaultPrice,
      @Pattern(regexp="^[A-Za-z]{3}$") String currency,@NotBlank String billingPolicy,UUID departmentId,boolean requiresOrder,
      @Size(max=2000) String changeReason) {
        OutpatientWorkflowService.CatalogInput toInput(){return new OutpatientWorkflowService.CatalogInput(
          departmentId,serviceCode,displayName,description,category,defaultPrice,currency,billingPolicy,requiresOrder,changeReason);}
    }
    public record BillingPolicyRequest(@NotBlank String defaultPolicy,boolean allowPostpaidOverride,
      boolean requirePaymentBeforeService,@Pattern(regexp="^[A-Za-z]{3}$") String currency) {}
    public record ScheduleRequest(@NotNull UUID departmentId,UUID servicePointId,UUID providerUserId,
      @Size(max=100) String resourceKey,@Min(0) @Max(6) int weekday,@NotNull LocalTime startsAt,
      @NotNull LocalTime endsAt,@Min(5) @Max(480) int slotMinutes,@NotNull LocalDate effectiveFrom,
      LocalDate effectiveUntil,@Size(max=80) String timezone,String bookingPolicy,@Min(1) @Max(20) Integer maxConcurrent) {
        OutpatientWorkflowService.ScheduleInput toInput(){return new OutpatientWorkflowService.ScheduleInput(
          departmentId,servicePointId,providerUserId,resourceKey,weekday,startsAt,endsAt,slotMinutes,effectiveFrom,effectiveUntil,timezone,
          bookingPolicy,maxConcurrent==null?1:maxConcurrent);}
    }
    public record RescheduleRequest(@NotNull UUID departmentId,UUID servicePointId,UUID providerUserId,UUID scheduleId,
      @NotNull OffsetDateTime startsAt,@NotNull OffsetDateTime endsAt,@NotBlank @Size(min=5,max=2000) String reason) {}
    public record AppointmentRequest(@NotNull UUID patientId,@NotNull UUID departmentId,UUID servicePointId,
      UUID providerUserId,UUID scheduleId,@NotNull OffsetDateTime startsAt,@NotNull OffsetDateTime endsAt,
      @Size(max=2000) String reason) {
        OutpatientWorkflowService.AppointmentInput toInput(){return new OutpatientWorkflowService.AppointmentInput(
          patientId,departmentId,servicePointId,providerUserId,scheduleId,startsAt,endsAt,reason);}
    }
    public record WalkInRequest(@NotNull UUID patientId,@NotNull UUID departmentId,@NotNull UUID servicePointId,@Size(max=2000) String reason) {}
    public record StatusRequest(@NotBlank String status) {}
    public record StatusReasonRequest(@NotBlank String status,@Size(max=2000) String reason) {}
    public record TriageProtocolRequest(@NotBlank @Size(max=60) String protocolCode,
      @NotBlank @Size(max=40) String protocolVersion,@NotBlank @Size(max=180) String displayName,
      @NotEmpty @Size(max=20) List<@NotBlank @Pattern(regexp="^[A-Za-z0-9_-]{1,40}$") String> acuityCodes,
      @NotNull LocalDate effectiveFrom,LocalDate effectiveUntil,
      @NotBlank @Size(min=5,max=2000) String changeReason) {}
    public record TriageProtocolRetirementRequest(@NotBlank @Size(min=5,max=2000) String reason) {}
    public record TriageRequest(@NotNull UUID patientId,UUID appointmentId,UUID queueTicketId,
      @DecimalMin("25.0") @DecimalMax("45.0") BigDecimal temperatureC,
      @Min(40) @Max(300) Integer systolicBp,@Min(20) @Max(200) Integer diastolicBp,
      @Min(20) @Max(250) Integer pulseBpm,@Min(4) @Max(80) Integer respiratoryRate,
      @DecimalMin("0") @DecimalMax("100") BigDecimal oxygenSaturation,
      @DecimalMin("0.2") @DecimalMax("500") BigDecimal weightKg,
      @DecimalMin("20") @DecimalMax("260") BigDecimal heightCm,@Min(0) @Max(10) Integer painScore,
      @Size(max=40) String acuityCode,@Size(max=60) String protocolCode,@Size(max=40) String protocolVersion,
      @Size(max=2000) String escalationReason,UUID handoffTo,@Size(max=4000) String notes) {
        OutpatientWorkflowService.TriageInput toInput(){return new OutpatientWorkflowService.TriageInput(
          patientId,appointmentId,queueTicketId,temperatureC,systolicBp,diastolicBp,pulseBpm,respiratoryRate,
          oxygenSaturation,weightKg,heightCm,painScore,acuityCode,protocolCode,protocolVersion,escalationReason,handoffTo,notes);}
    }
    public record EncounterRequest(@NotNull UUID patientId,UUID appointmentId,UUID queueTicketId,
      @NotBlank String encounterType,UUID attendingUserId) {
        OutpatientWorkflowService.EncounterInput toInput(){return new OutpatientWorkflowService.EncounterInput(patientId,appointmentId,queueTicketId,encounterType,attendingUserId);}
    }
    public record NoteRequest(@NotBlank String noteType,@NotBlank @Size(max=50000) String content,
      UUID amendsNoteId,@Size(max=2000) String amendmentReason) {
        OutpatientWorkflowService.NoteInput toInput(){return new OutpatientWorkflowService.NoteInput(noteType,content,amendsNoteId,amendmentReason);}
    }
    public record DiagnosisRequest(@NotBlank @Size(max=40) String codeSystem,@NotBlank @Size(max=40) String code,
      @NotBlank @Size(max=240) String displayText,@NotBlank String diagnosisType) {
        OutpatientWorkflowService.DiagnosisInput toInput(){return new OutpatientWorkflowService.DiagnosisInput(codeSystem,code,displayText,diagnosisType);}
    }
    public record OrderRequest(@NotNull UUID serviceId,@Size(max=24) String priorityCode,@Size(max=4000) String clinicalIndication) {
      OutpatientWorkflowService.OrderInput toInput(){return new OutpatientWorkflowService.OrderInput(serviceId,priorityCode,clinicalIndication);}
    }
    public record InvoiceLineRequest(@NotNull UUID serviceId,UUID orderId,@NotNull @DecimalMin(value="0.001") BigDecimal quantity,
      @DecimalMin("0.00") BigDecimal unitPrice,@Size(max=2000) String priceOverrideReason) {
      OutpatientWorkflowService.InvoiceLineInput toInput(){return new OutpatientWorkflowService.InvoiceLineInput(serviceId,orderId,quantity,unitPrice,priceOverrideReason);}
    }
    public record InvoiceVoidRequest(@NotBlank @Size(min=5,max=2000) String reason) {}
    public record InvoiceRequest(@NotNull UUID patientId,UUID encounterId,String billingPolicy,
      @NotEmpty @Size(max=100) List<@Valid InvoiceLineRequest> lines) {
      OutpatientWorkflowService.InvoiceInput toInput(){return new OutpatientWorkflowService.InvoiceInput(patientId,encounterId,billingPolicy,
        lines.stream().map(InvoiceLineRequest::toInput).toList());}
    }
    public record PaymentRequest(@NotNull @DecimalMin(value="0.01") BigDecimal amount,
      @Pattern(regexp="^[A-Za-z]{3}$") String currency,@NotBlank String method,
      @Size(max=160) String externalReference,@NotBlank @Size(max=120) String idempotencyKey) {
      OutpatientWorkflowService.PaymentInput toInput(){return new OutpatientWorkflowService.PaymentInput(amount,currency,method,externalReference,idempotencyKey);}
    }
    public record PaymentReversalRequest(@NotBlank String status,@NotBlank @Size(min=5,max=2000) String reason) {}
    public record RefundRequest(@NotNull @DecimalMin(value="0.01") BigDecimal amount,
      @Pattern(regexp="^[A-Za-z]{3}$") String currency,@NotBlank @Size(min=5,max=2000) String reason,
      @Size(max=160) String externalReference,@NotBlank @Size(max=120) String idempotencyKey) {}
    public record FollowUpRequest(@NotNull UUID patientId,UUID encounterId,@NotNull OffsetDateTime dueAt,
      @NotBlank @Size(max=40) String taskType,@NotBlank @Size(max=4000) String instructions,UUID assignedTo) {
      OutpatientWorkflowService.FollowUpInput toInput(){return new OutpatientWorkflowService.FollowUpInput(patientId,encounterId,dueAt,taskType,instructions,assignedTo);}
    }
    public record FollowUpTransitionRequest(@NotBlank String status,@Size(max=2000) String note) {}
}

@RestControllerAdvice(basePackageClasses=OutpatientController.class)
class OutpatientExceptionHandler {
    @ExceptionHandler(AccessDeniedException.class)
    ResponseEntity<Map<String,Object>> forbidden(AccessDeniedException e){return error(HttpStatus.FORBIDDEN,"FORBIDDEN","You do not have permission for this facility action");}
    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<Map<String,Object>> invalid(IllegalArgumentException e){return error(HttpStatus.BAD_REQUEST,"INVALID_REQUEST",e.getMessage());}
    @ExceptionHandler(EmptyResultDataAccessException.class)
    ResponseEntity<Map<String,Object>> missing(EmptyResultDataAccessException e){return error(HttpStatus.NOT_FOUND,"NOT_FOUND","The requested outpatient resource was not found");}
    @ExceptionHandler(IllegalStateException.class)
    ResponseEntity<Map<String,Object>> conflict(IllegalStateException e){return error(HttpStatus.CONFLICT,"STATE_CONFLICT",e.getMessage());}
    @ExceptionHandler(DataIntegrityViolationException.class)
    ResponseEntity<Map<String,Object>> dataConflict(DataIntegrityViolationException e){return error(HttpStatus.CONFLICT,"CONFLICT","The requested change conflicts with existing outpatient records");}
    private ResponseEntity<Map<String,Object>> error(HttpStatus status,String code,String message){
      return ResponseEntity.status(status).body(Map.of("status",status.value(),"code",code,"message",message==null?code:message));
    }
}