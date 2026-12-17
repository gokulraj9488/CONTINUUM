package com.continuum.platform.web;

import com.continuum.platform.error.AuthorisationDeniedException;
import com.continuum.platform.error.ConflictException;
import com.continuum.platform.error.NotFoundException;
import com.continuum.platform.error.ValidationException;
import com.continuum.platform.tenancy.MissingTenantContextException;
import jakarta.validation.ConstraintViolationException;
import java.sql.SQLException;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/**
 * One consistent error shape for the whole API (RFC 9457 problem details with a stable {@code code}
 * and the request {@code correlationId}). Unexpected errors return a generic message; details stay
 * in the server log.
 */
@RestControllerAdvice
public class ApiExceptionHandler extends ResponseEntityExceptionHandler {

  private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

  @ExceptionHandler(ValidationException.class)
  ProblemDetail validation(ValidationException e) {
    return Problems.of(HttpStatus.BAD_REQUEST, e.code(), "Invalid request", e.getMessage());
  }

  @ExceptionHandler(NotFoundException.class)
  ProblemDetail notFound(NotFoundException e) {
    return Problems.of(HttpStatus.NOT_FOUND, "NOT_FOUND", "Not found", e.getMessage());
  }

  @ExceptionHandler(com.continuum.platform.error.UnauthenticatedException.class)
  ProblemDetail unauthenticated(com.continuum.platform.error.UnauthenticatedException e) {
    return Problems.of(HttpStatus.UNAUTHORIZED, e.code(), "Unauthorized", e.getMessage());
  }

  @ExceptionHandler(com.continuum.platform.error.TooManyRequestsException.class)
  ProblemDetail tooMany(com.continuum.platform.error.TooManyRequestsException e) {
    return Problems.of(HttpStatus.TOO_MANY_REQUESTS, e.code(), "Too many requests", e.getMessage());
  }

  @ExceptionHandler(ConflictException.class)
  ProblemDetail conflict(ConflictException e) {
    return Problems.of(HttpStatus.CONFLICT, e.code(), "Conflict", e.getMessage());
  }

  @ExceptionHandler(com.continuum.platform.error.ServiceUnavailableException.class)
  ProblemDetail unavailable(com.continuum.platform.error.ServiceUnavailableException e) {
    return Problems.of(
        HttpStatus.SERVICE_UNAVAILABLE, e.code(), "Service unavailable", e.getMessage());
  }

  @ExceptionHandler(AuthorisationDeniedException.class)
  ProblemDetail denied(AuthorisationDeniedException e) {
    return Problems.of(HttpStatus.FORBIDDEN, "FORBIDDEN", "Forbidden", e.getMessage());
  }

  @ExceptionHandler(ConstraintViolationException.class)
  ProblemDetail constraint(ConstraintViolationException e) {
    ProblemDetail p =
        Problems.of(
            HttpStatus.BAD_REQUEST,
            "VALIDATION_FAILED",
            "Invalid request",
            "Request validation failed");
    p.setProperty(
        "violations",
        e.getConstraintViolations().stream()
            .map(v -> v.getPropertyPath() + ": " + v.getMessage())
            .sorted()
            .toList());
    return p;
  }

  @ExceptionHandler(MethodArgumentTypeMismatchException.class)
  ProblemDetail typeMismatch(MethodArgumentTypeMismatchException e) {
    return Problems.of(
        HttpStatus.BAD_REQUEST,
        "INVALID_PARAMETER",
        "Invalid request",
        "Parameter '" + e.getName() + "' is invalid");
  }

  @ExceptionHandler(MissingTenantContextException.class)
  ProblemDetail missingTenant(MissingTenantContextException e) {
    log.error("Tenant context was missing for a tenant-scoped operation");
    return Problems.of(
        HttpStatus.INTERNAL_SERVER_ERROR,
        "TENANT_CONTEXT_MISSING",
        "Server error",
        "The request could not be processed");
  }

  @ExceptionHandler(DataAccessException.class)
  ProblemDetail dataAccess(DataAccessException e) {
    log.error("Database error: {}", e.getClass().getSimpleName());
    return Problems.of(
        HttpStatus.INTERNAL_SERVER_ERROR,
        "DATABASE_ERROR",
        "Server error",
        "The request could not be processed");
  }

  @ExceptionHandler(Exception.class)
  ProblemDetail unexpected(Exception e) {
    log.error("Unexpected error: {}", causes(e));
    return Problems.of(
        HttpStatus.INTERNAL_SERVER_ERROR,
        "INTERNAL_ERROR",
        "Server error",
        "The request could not be processed");
  }

  /** Class names and SQLState only: exception messages can embed row values. */
  static String causes(Throwable e) {
    StringBuilder out = new StringBuilder(e.getClass().getName());
    int depth = 0;
    for (Throwable t = e.getCause(); t != null && depth < 10; t = t.getCause(), depth++) {
      out.append(" <- ").append(t.getClass().getName());
      if (t instanceof SQLException sql && sql.getSQLState() != null) {
        out.append(" sqlstate=").append(sql.getSQLState());
      }
    }
    return out.toString();
  }

  @Override
  protected ResponseEntity<Object> handleMethodArgumentNotValid(
      MethodArgumentNotValidException e,
      HttpHeaders headers,
      HttpStatusCode status,
      WebRequest request) {
    ProblemDetail p =
        Problems.of(
            HttpStatus.BAD_REQUEST,
            "VALIDATION_FAILED",
            "Invalid request",
            "Request validation failed");
    List<String> violations =
        e.getBindingResult().getFieldErrors().stream()
            .map(f -> f.getField() + ": " + f.getDefaultMessage())
            .sorted()
            .toList();
    p.setProperty("violations", violations);
    return ResponseEntity.badRequest().headers(headers).body(p);
  }

  @Override
  protected ResponseEntity<Object> handleHttpMessageNotReadable(
      HttpMessageNotReadableException e,
      HttpHeaders headers,
      HttpStatusCode status,
      WebRequest request) {
    ProblemDetail p =
        Problems.of(
            HttpStatus.BAD_REQUEST,
            "MALFORMED_REQUEST",
            "Invalid request",
            "The request body is malformed");
    return ResponseEntity.badRequest().headers(headers).body(p);
  }
}
