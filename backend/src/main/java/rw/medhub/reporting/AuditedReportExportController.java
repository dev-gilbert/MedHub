package rw.medhub.reporting;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/facilities/{facilityId}/report-exports")
public class AuditedReportExportController {
    private final AuditedReportExportService exports;
    public AuditedReportExportController(AuditedReportExportService exports){this.exports=exports;}

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public AuditedReportExportService.ExportReceipt request(@PathVariable UUID facilityId,@Valid @RequestBody ExportRequest r){
        return exports.request(facilityId,new AuditedReportExportService.ExportRequest(
            r.reportType(),r.purpose(),r.format(),r.columns(),r.filters()));
    }

    @GetMapping("/{exportId}/download")
    public ResponseEntity<Resource> download(@PathVariable UUID facilityId,@PathVariable UUID exportId){
        var decision=exports.authorizeDownload(facilityId,exportId);
        if(decision.errorCode()!=null){
            HttpStatus status="EXPORT_EXPIRED".equals(decision.errorCode())?HttpStatus.GONE:
                "OBJECT_UNAVAILABLE".equals(decision.errorCode())?HttpStatus.NOT_FOUND:HttpStatus.SERVICE_UNAVAILABLE;
            return ResponseEntity.status(status).cacheControl(org.springframework.http.CacheControl.noStore()).build();
        }
        var file=decision.file();
        Path path=file.path();
        return ResponseEntity.ok()
            .contentType(MediaType.parseMediaType("text/csv"))
            .header(HttpHeaders.CONTENT_DISPOSITION,"attachment; filename=\""+file.fileName()+"\"")
            .header(HttpHeaders.CACHE_CONTROL,"no-store, private")
            .header("X-Content-Type-Options","nosniff")
            .body(new FileSystemResource(path));
    }

    public record ExportRequest(@NotBlank String reportType,@NotBlank @Size(min=10,max=2000) String purpose,
        @NotBlank String format,@NotEmpty @Size(max=6) List<@NotBlank String> columns,Map<String,Object> filters){}
}
