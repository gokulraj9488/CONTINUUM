package com.continuum.platform.web;

import java.net.URI;
import org.slf4j.MDC;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;

/**
 * Builds RFC 9457 problem responses. Details never echo request content or internal exception
 * messages.
 */
public final class Problems {

  private Problems() {}

  public static ProblemDetail of(HttpStatus status, String code, String title, String detail) {
    ProblemDetail p = ProblemDetail.forStatusAndDetail(status, detail);
    p.setType(URI.create("urn:continuum:problem:" + code.toLowerCase().replace('_', '-')));
    p.setTitle(title);
    p.setProperty("code", code);
    String correlation = MDC.get(CorrelationIdFilter.MDC_KEY);
    if (correlation != null) {
      p.setProperty("correlationId", correlation);
    }
    return p;
  }
}
