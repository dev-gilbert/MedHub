package rw.medhub.pharmacy;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/facilities/{facilityId}/pharmacy/supply")
public class PharmacySupplyController {
    private final PharmacySupplyService service;
    public PharmacySupplyController(PharmacySupplyService service) { this.service=service; }

    @GetMapping("/valuation")
    public Map<String,Object> valuation(@PathVariable UUID facilityId) {
        return service.valuation(facilityId);
    }
    @GetMapping("/alerts")
    public List<Map<String,Object>> alerts(@PathVariable UUID facilityId) {
        return service.alerts(facilityId);
    }

    @PostMapping("/reorder-levels") @ResponseStatus(HttpStatus.NO_CONTENT)
    public void reorderLevel(@PathVariable UUID facilityId,@Valid @RequestBody ReorderLevelRequest request) {
        service.setReorderLevel(facilityId,request.medicationId(),request.minimumOnHandQuantity(),request.nearExpiryDays());
    }
    @GetMapping("/suppliers")
    public List<Map<String,Object>> suppliers(@PathVariable UUID facilityId) {
        return service.suppliers(facilityId);
    }

    @PostMapping("/suppliers") @ResponseStatus(HttpStatus.CREATED)
    public Map<String,UUID> supplier(@PathVariable UUID facilityId,@Valid @RequestBody SupplierRequest request) {
        return Map.of("id",service.supplier(facilityId,request.code(),request.name(),request.phone(),request.email()));
    }

    @GetMapping("/purchase-orders")
    public List<Map<String,Object>> purchaseOrders(@PathVariable UUID facilityId) {
        return service.purchaseOrders(facilityId);
    }

    @PostMapping("/purchase-orders") @ResponseStatus(HttpStatus.CREATED)
    public Map<String,UUID> purchaseOrder(@PathVariable UUID facilityId,@Valid @RequestBody PurchaseOrderRequest request) {
        List<PharmacySupplyService.PurchaseLine> lines=request.lines().stream()
            .map(line->new PharmacySupplyService.PurchaseLine(line.medicationId(),line.quantity(),line.unitCost())).toList();
        return Map.of("id",service.purchaseOrder(facilityId,request.supplierId(),request.orderNumber(),lines));
    }

    @GetMapping("/purchase-orders/{orderId}/lines")
    public List<Map<String,Object>> purchaseOrderLines(@PathVariable UUID facilityId,@PathVariable UUID orderId) {
        return service.purchaseOrderLines(facilityId,orderId);
    }

    @PostMapping("/purchase-orders/{orderId}/approve") @ResponseStatus(HttpStatus.NO_CONTENT)
    public void approve(@PathVariable UUID facilityId,@PathVariable UUID orderId) {
        service.approvePurchaseOrder(facilityId,orderId);
    }

    @PostMapping("/purchase-orders/{orderId}/receipts") @ResponseStatus(HttpStatus.CREATED)
    public Map<String,UUID> receive(@PathVariable UUID facilityId,@PathVariable UUID orderId,@Valid @RequestBody ReceiptRequest request) {
        List<PharmacySupplyService.ReceiptLine> lines=request.lines().stream()
            .map(line->new PharmacySupplyService.ReceiptLine(line.purchaseOrderLineId(),line.lotNumber(),line.expiryDate(),line.quantity())).toList();
        return Map.of("id",service.receive(facilityId,orderId,request.receiptNumber(),request.idempotencyKey(),lines));
    }

    @PostMapping("/transfers") @ResponseStatus(HttpStatus.CREATED)
    public Map<String,UUID> transfer(@PathVariable UUID facilityId,@Valid @RequestBody TransferRequest request) {
        return Map.of("id",service.transfer(facilityId,request.destinationFacilityId(),request.sourceLotId(),request.quantity(),request.idempotencyKey()));
    }

    @PostMapping("/stocktakes") @ResponseStatus(HttpStatus.CREATED)
    public Map<String,UUID> stocktake(@PathVariable UUID facilityId,@Valid @RequestBody StocktakeRequest request) {
        List<PharmacySupplyService.StocktakeLine> lines=request.lines().stream()
            .map(line->new PharmacySupplyService.StocktakeLine(line.lotId(),line.countedQuantity())).toList();
        return Map.of("id",service.stocktake(facilityId,request.reference(),request.idempotencyKey(),lines));
    }

    @PostMapping("/reconciliations") @ResponseStatus(HttpStatus.CREATED)
    public Map<String,UUID> reconcile(@PathVariable UUID facilityId) {
        return Map.of("id",service.reconcile(facilityId));
    }

    public record ReorderLevelRequest(@NotNull UUID medicationId,@NotNull @DecimalMin("0.00") @Digits(integer=9,fraction=3) BigDecimal minimumOnHandQuantity,@Min(0) @Max(365) int nearExpiryDays) {}
    public record SupplierRequest(@NotBlank @Size(max=80) String code,@NotBlank @Size(max=180) String name,
        @Size(max=40) String phone,@Email @Size(max=254) String email) {}
    public record PurchaseLineRequest(@NotNull UUID medicationId,
        @NotNull @DecimalMin("0.001") @Digits(integer=9,fraction=3) BigDecimal quantity,
        @NotNull @DecimalMin("0.00") @Digits(integer=12,fraction=2) BigDecimal unitCost) {}
    public record PurchaseOrderRequest(@NotNull UUID supplierId,@NotBlank @Size(max=100) String orderNumber,
        @NotEmpty @Size(max=200) List<@Valid PurchaseLineRequest> lines) {}
    public record ReceiptLineRequest(@NotNull UUID purchaseOrderLineId,@NotBlank @Size(max=100) String lotNumber,
        @NotNull LocalDate expiryDate,@NotNull @DecimalMin("0.001") @Digits(integer=9,fraction=3) BigDecimal quantity) {}
    public record ReceiptRequest(@NotBlank @Size(max=100) String receiptNumber,@NotBlank @Size(max=120) String idempotencyKey,
        @NotEmpty @Size(max=200) List<@Valid ReceiptLineRequest> lines) {}
    public record TransferRequest(@NotNull UUID destinationFacilityId,@NotNull UUID sourceLotId,
        @NotNull @DecimalMin("0.001") @Digits(integer=9,fraction=3) BigDecimal quantity,@NotBlank @Size(max=120) String idempotencyKey) {}
    public record StocktakeLineRequest(@NotNull UUID lotId,@NotNull @DecimalMin("0.00") @Digits(integer=9,fraction=3) BigDecimal countedQuantity) {}
    public record StocktakeRequest(@NotBlank @Size(max=100) String reference,@NotBlank @Size(max=120) String idempotencyKey,
        @NotEmpty @Size(max=500) List<@Valid StocktakeLineRequest> lines) {}
}
