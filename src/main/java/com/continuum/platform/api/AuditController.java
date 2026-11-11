package com.continuum.platform.api;

import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.audit.AuditQueryService;
import com.continuum.platform.audit.AuditRecordView;
import com.continuum.platform.audit.AuditVerificationResult;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping(path = "/api/v1/audit", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "Audit")
public class AuditController {

  private final AuditQueryService audit;

  public AuditController(AuditQueryService audit) {
    this.audit = audit;
  }

  @GetMapping("/records")
  @Operation(
      operationId = "listAuditRecords",
      summary = "List the tenant's audit records in sequence order")
  public List<AuditRecordView> records(
      CommandContext ctx,
      @RequestParam(defaultValue = "0") long afterSequence,
      @RequestParam(defaultValue = "100") int limit) {
    return audit.list(ctx, afterSequence, limit);
  }

  @PostMapping("/verification")
  @Operation(
      operationId = "verifyAuditChain",
      summary =
          "Recompute the tenant's audit hash chain and report the first inconsistency, with its limits")
  public AuditVerificationResult verify(CommandContext ctx) {
    return audit.verify(ctx);
  }
}
