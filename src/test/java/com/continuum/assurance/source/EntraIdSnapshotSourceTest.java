package com.continuum.assurance.source;

import static org.assertj.core.api.Assertions.assertThat;

import com.continuum.assurance.source.SnapshotSource.Credentials;
import com.continuum.assurance.source.SnapshotSource.FailureClass;
import com.continuum.assurance.source.SnapshotSource.FetchResult;
import com.continuum.demo.EntraStubServer;
import com.continuum.demo.EntraStubServer.Mode;
import com.continuum.demo.EntraStubServer.StubRole;
import com.continuum.demo.EntraStubServer.StubUser;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/**
 * The Entra connector against an in-process stub: paging, throttling, retries, errors, fail closed.
 */
class EntraIdSnapshotSourceTest {

  private static final String SECRET = "synthetic-client-secret-for-tests";
  private static final String DIR = "11111111-1111-1111-1111-111111111111";
  private static final String CLIENT = "22222222-2222-2222-2222-222222222222";

  private static String guid(int n) {
    return String.format("00000000-0000-0000-0000-%012d", n);
  }

  private EntraStubServer stub;
  private final List<Long> sleeps = new ArrayList<>();

  @BeforeEach
  void start() {
    List<StubUser> users = new ArrayList<>();
    for (int i = 1; i <= 5; i++) {
      users.add(new StubUser(guid(i), "user" + i + "@synthetic.test", i != 3, "EMP-" + i));
    }
    stub =
        EntraStubServer.start(
            SECRET,
            users,
            List.of(new StubRole(guid(900), "Global Administrator", List.of(guid(1)))),
            2);
  }

  @AfterEach
  void stop() {
    stub.close();
  }

  private EntraIdSnapshotSource source(int maxAttempts, int maxPages) {
    var props =
        new EntraProperties(
            true, stub.baseUrl(), stub.baseUrl(), maxAttempts, 100, 60, 5, maxPages, 1000);
    return new EntraIdSnapshotSource(
        props, HttpClient.newHttpClient(), sleeps::add, JsonMapper.builder().build());
  }

  private Credentials creds() {
    return new Credentials(DIR, CLIENT, SECRET.getBytes(StandardCharsets.UTF_8));
  }

  private static String text(FetchResult r) {
    return new String(r.content(), StandardCharsets.UTF_8);
  }

  @Test
  void aCompleteReadPagesThroughEveryUserAndMarksDirectoryRoleHoldersPrivileged() {
    FetchResult r = source(3, 50).fetch(creds());
    assertThat(r.complete()).as(r.message()).isTrue();
    assertThat(r.stats().users()).isEqualTo(5);
    assertThat(r.stats().pages()).isGreaterThanOrEqualTo(5); // 3 user pages + roles + members
    String csv = text(r);
    assertThat(csv)
        .startsWith(
            "provider,account_id,employee_ref,account_status,privileged,role,source_record_id");
    assertThat(csv)
        .contains("entra,user1@synthetic.test,EMP-1,ENABLED,true,Global Administrator," + guid(1))
        .contains("entra,user3@synthetic.test,EMP-3,DISABLED,false,User," + guid(3));
    assertThat(csv.lines().count()).isEqualTo(6);
    // Same input, same bytes: the evidence hash is reproducible.
    assertThat(text(source(3, 50).fetch(creds()))).isEqualTo(csv);
  }

  @Test
  void throttlingIsRetriedHonouringRetryAfterAndThenSucceeds() {
    stub.mode(Mode.THROTTLE_ONCE);
    FetchResult r = source(4, 50).fetch(creds());
    assertThat(r.complete()).as(r.message()).isTrue();
    assertThat(sleeps).contains(1000L);
  }

  @Test
  void throttlingThatNeverEndsFailsAfterTheConfiguredAttemptsWithNoContent() {
    stub.mode(Mode.THROTTLE_ALWAYS);
    FetchResult r = source(3, 50).fetch(creds());
    assertThat(r.complete()).isFalse();
    assertThat(r.content()).isNull();
    assertThat(r.failure()).isEqualTo(FailureClass.RATE_LIMITED);
    assertThat(r.stats().attempts())
        .isEqualTo(4); // one token request, then three throttled attempts
  }

  @Test
  void aWrongOrExpiredCredentialFailsClosedAndSaysWhichWithoutEchoingIt() {
    stub.mode(Mode.BAD_SECRET);
    FetchResult bad = source(3, 50).fetch(creds());
    assertThat(bad.failure()).isEqualTo(FailureClass.AUTH_FAILED);
    stub.mode(Mode.EXPIRED_SECRET);
    FetchResult expired = source(3, 50).fetch(creds());
    assertThat(expired.failure()).isEqualTo(FailureClass.CREDENTIAL_EXPIRED);
    for (FetchResult r : List.of(bad, expired)) {
      assertThat(r.complete()).isFalse();
      assertThat(r.message()).doesNotContain(SECRET).doesNotContain(stub.issuedToken());
    }
    assertThat(new Credentials(DIR, CLIENT, SECRET.getBytes(StandardCharsets.UTF_8)).toString())
        .doesNotContain(SECRET);
  }

  @Test
  void aMissingPermissionIsReportedAsForbidden() {
    stub.mode(Mode.FORBIDDEN);
    assertThat(source(3, 50).fetch(creds()).failure()).isEqualTo(FailureClass.FORBIDDEN);
  }

  @Test
  void aFailureHalfwayThroughNeverYieldsAPartialPopulation() {
    stub.mode(Mode.SERVER_ERROR_ON_PAGE_2);
    FetchResult r = source(3, 50).fetch(creds());
    assertThat(r.complete()).isFalse();
    assertThat(r.content()).isNull();
    assertThat(r.failure()).isEqualTo(FailureClass.UNAVAILABLE);
    assertThat(r.stats().users()).isEqualTo(2); // the first page was read, and discarded
  }

  @Test
  void invalidRecordsMalformedPagesEmptyDirectoriesAndConflictsAreAllRefused() {
    stub.mode(Mode.INVALID_USER);
    assertThat(source(3, 50).fetch(creds()).failure()).isEqualTo(FailureClass.INVALID_DATA);
    stub.mode(Mode.MALFORMED_PAGE);
    assertThat(source(3, 50).fetch(creds()).failure()).isEqualTo(FailureClass.INVALID_DATA);
    stub.mode(Mode.EMPTY);
    FetchResult empty = source(3, 50).fetch(creds());
    assertThat(empty.failure()).isEqualTo(FailureClass.INVALID_DATA);
    assertThat(empty.content()).isNull();
    stub.mode(Mode.CONFLICTING_DUPLICATE);
    assertThat(source(3, 50).fetch(creds()).failure()).isEqualTo(FailureClass.CONFLICTING_DATA);
  }

  @Test
  void anIdenticalDuplicateIsCountedAndDroppedNotReportedTwice() {
    stub.mode(Mode.IDENTICAL_DUPLICATE);
    FetchResult r = source(3, 50).fetch(creds());
    assertThat(r.complete()).as(r.message()).isTrue();
    assertThat(r.stats().duplicates()).isEqualTo(1);
    assertThat(text(r).lines().count()).isEqualTo(6);
  }

  @Test
  void aPagingLinkToAnotherHostIsNeverFollowedSoTheTokenGoesNowhereElse() {
    stub.mode(Mode.UNTRUSTED_LINK);
    FetchResult r = source(3, 50).fetch(creds());
    assertThat(r.failure()).isEqualTo(FailureClass.UNTRUSTED_LINK);
    assertThat(r.content()).isNull();
  }

  @Test
  void tooManyPagesStopsTheReadAndNeverReturnsWhatWasRead() {
    FetchResult r = source(3, 2).fetch(creds());
    assertThat(r.failure()).isEqualTo(FailureClass.PAGE_LIMIT);
    assertThat(r.content()).isNull();
  }

  @Test
  void anUnreachableDirectoryFailsAsANetworkErrorAfterRetries() {
    EntraIdSnapshotSource s = source(2, 50);
    stub.close();
    FetchResult r = s.fetch(creds());
    assertThat(r.failure()).isEqualTo(FailureClass.NETWORK_ERROR);
    assertThat(sleeps).isNotEmpty();
  }

  @Test
  void aBadlyShapedConnectionIsRefusedBeforeAnyRequest() {
    int before = stub.requestCount();
    FetchResult r =
        source(3, 50)
            .fetch(new Credentials("not-a-guid", CLIENT, SECRET.getBytes(StandardCharsets.UTF_8)));
    assertThat(r.failure()).isEqualTo(FailureClass.AUTH_FAILED);
    assertThat(stub.requestCount()).isEqualTo(before);
  }

  @Test
  void plainHttpToARealHostIsRefusedBeforeAnyRequestButLoopbackIsAllowed() {
    assertThat(EntraIdSnapshotSource.transportAllowed("https://graph.microsoft.com")).isTrue();
    assertThat(EntraIdSnapshotSource.transportAllowed("http://127.0.0.1:8080")).isTrue();
    assertThat(EntraIdSnapshotSource.transportAllowed("http://graph.microsoft.com")).isFalse();
    assertThat(EntraIdSnapshotSource.transportAllowed("http://evil.example")).isFalse();
    assertThat(EntraIdSnapshotSource.transportAllowed("not a url")).isFalse();
  }
}
