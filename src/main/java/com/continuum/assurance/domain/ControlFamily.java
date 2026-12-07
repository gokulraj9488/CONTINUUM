package com.continuum.assurance.domain;

import com.continuum.assurance.domain.AssuranceModel.ClaimResult;
import com.continuum.assurance.domain.AssuranceModel.Inputs;
import com.continuum.assurance.domain.AssuranceModel.TestOutcome;
import java.util.List;
import java.util.Map;

/**
 * One control family: a kind of control CONTINUUM can test independently (for example a privileged
 * access review). Everything that differs between families lives behind this interface; evidence
 * handling, run orchestration, the verdict decision table, human review, signing, replay and
 * erasure are shared and know nothing about any particular family.
 *
 * <p>A family is plain, compiled-in Java (ADR-031): there is no dynamic loading. Like a test, a
 * family must be a pure function of its inputs.
 */
public interface ControlFamily {

  /**
   * The value of {@code controlFamily} in a submitted assessment, for example {@code
   * PRIVILEGED_ACCESS_REVIEW}. Stored with every assessment version and run.
   */
  String key();

  String displayName();

  /** The claim types an assessment of this family may make. Other types are refused at intake. */
  List<String> claimTypes();

  /**
   * The population snapshot kinds a run of this family consumes, for example {@code HR} and {@code
   * IDENTITY}.
   */
  List<String> requiredSnapshotKinds();

  /** Every version of every test of this family. Test ids are unique across families. */
  List<ControlTest> tests();

  /**
   * Maps each claim to the tests that establish it and the resulting outcome. Called by the shared
   * engine after the tests ran; {@code outcomes} and {@code stats} are keyed by test id.
   */
  List<ClaimResult> evaluateClaims(
      Inputs inputs, Map<String, TestOutcome> outcomes, Map<String, Map<String, Object>> stats);
}
