package com.continuum.assurance;

import static org.assertj.core.api.Assertions.assertThat;

import com.continuum.assurance.api.AssuranceRequestLimitFilter;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/**
 * Upload size is bounded before any byte is read. There is no streaming path to defend: a body
 * without a declared length is refused, a declared length above the limit is refused, and the
 * servlet container does not deliver more bytes than were declared.
 */
class RequestBoundsTest {

  private final AssuranceProperties props = new AssuranceProperties("k", 1000, 35, 35, 365);
  private final AssuranceRequestLimitFilter filter = new AssuranceRequestLimitFilter(props);

  /** A null body models a chunked request: no declared length. */
  private MockHttpServletResponse send(String method, String uri, Integer size) throws Exception {
    MockHttpServletRequest req = new MockHttpServletRequest(method, uri);
    if (size != null) {
      req.setContent(new byte[size]);
    }
    MockHttpServletResponse resp = new MockHttpServletResponse();
    filter.doFilter(req, resp, new MockFilterChain());
    return resp;
  }

  @Test
  void aBodyLargerThanTheLimitIsRefusedBeforeItIsRead() throws Exception {
    // limit = (1000 * 4 + 2) / 3 + 64 KiB
    MockHttpServletResponse r = send("POST", "/api/v1/assurance/evidence", 70_000);
    assertThat(r.getStatus()).isEqualTo(413);
    assertThat(r.getContentAsString()).contains("REQUEST_TOO_LARGE");
  }

  @Test
  void aBodyWithNoDeclaredLengthIsRefused() throws Exception {
    MockHttpServletResponse r = send("PUT", "/api/v1/assurance/retention/LOW", null);
    assertThat(r.getStatus()).isEqualTo(411);
    assertThat(r.getContentAsString()).contains("LENGTH_REQUIRED");
  }

  @Test
  void aBodyWithinTheLimitPasses() throws Exception {
    assertThat(send("POST", "/api/v1/assurance/evidence", 100).getStatus()).isEqualTo(200);
  }

  @Test
  void otherEndpointsAndMethodsAreNotAffected() throws Exception {
    assertThat(send("POST", "/api/v1/other", 70_000).getStatus()).isEqualTo(200);
    assertThat(send("GET", "/api/v1/assurance/runs", null).getStatus()).isEqualTo(200);
  }
}
