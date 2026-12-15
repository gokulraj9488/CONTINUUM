package com.continuum.platform.identity;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class StepTimingsTest {

  @Test
  void reportsEachStepInOrderIncludingTheOneThatWasRunningWhenItStopped() {
    AtomicLong now = new AtomicLong(5_000_000_000L);
    StepTimings t = new StepTimings(now::get);
    t.start("connect");
    now.addAndGet(9_460_000_000L);
    t.start("provision");
    now.addAndGet(12_000_000L);
    assertThat(t.stop()).isEqualTo(9_472);
    assertThat(t).hasToString("connectMs=9460 provisionMs=12");
    // Stopping again changes nothing that was recorded.
    t.stop();
    assertThat(t).hasToString("connectMs=9460 provisionMs=12");
  }
}
