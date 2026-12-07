package com.continuum.assurance.domain;

import com.continuum.assurance.domain.AssuranceModel.Entry;
import com.continuum.assurance.domain.AssuranceModel.Finding;
import com.continuum.assurance.domain.AssuranceModel.Inputs;
import com.continuum.assurance.domain.AssuranceModel.TestOutcome;
import java.util.List;
import java.util.Map;

/**
 * One versioned, deterministic control test. A test is plain Java compiled into the application:
 * there is no dynamic code loading and no plugin mechanism. Changing the logic of a test requires a
 * new {@code version()}; old versions stay registered so past runs can be replayed against exactly
 * the logic they originally used.
 */
public interface ControlTest {

  String id();

  int version();

  String name();

  String description();

  String family();

  /** Which snapshots or evidence the test reads (documentation, and used to explain why it ran). */
  List<String> requiredInputs();

  /** Tests that must PASS first; if one does not, this test is INCONCLUSIVE and says why. */
  List<String> prerequisites();

  /** Must be a pure function of {@link Inputs}: no clock, no randomness, no I/O. */
  Result run(Inputs inputs);

  record Result(
      TestOutcome outcome,
      String summary,
      Map<String, Object> stats,
      List<Finding> findings,
      List<Entry> entries) {}
}
