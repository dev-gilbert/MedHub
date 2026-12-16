package rw.medhub.platform.organization;

import java.time.Instant;
import java.util.Map;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice(basePackageClasses = OrganizationAdministrationController.class)
class OrganizationAdministrationExceptionHandler {
    @ExceptionHandler(SecurityException.class)
    ResponseEntity<Map<String,Object>> forbidden(SecurityException exception) {
        return response(HttpStatus.FORBIDDEN, "FORBIDDEN", "You do not have permission to perform this operation");
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<Map<String,Object>> invalid(IllegalArgumentException exception) {
        return response(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", exception.getMessage());
    }

    @ExceptionHandler(EmptyResultDataAccessException.class)
    ResponseEntity<Map<String,Object>> notFound(EmptyResultDataAccessException exception) {
        return response(HttpStatus.NOT_FOUND, "NOT_FOUND", "The requested organization resource was not found");
    }

    @ExceptionHandler(IllegalStateException.class)
    ResponseEntity<Map<String,Object>> stateConflict(IllegalStateException exception) {
        return response(HttpStatus.CONFLICT, "STATE_CONFLICT", exception.getMessage());
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    ResponseEntity<Map<String,Object>> conflict(DataIntegrityViolationException exception) {
        return response(HttpStatus.CONFLICT, "CONFLICT", "The requested change conflicts with existing organization data");
    }

    private ResponseEntity<Map<String,Object>> response(HttpStatus status, String code, String message) {
        return ResponseEntity.status(status).body(Map.of(
            "timestamp", Instant.now().toString(), "status", status.value(),
            "code", code, "message", message == null ? code : message));
    }
}
