package com.continuum.assurance.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.continuum.assurance.domain.AssuranceModel.HrRecord;
import com.continuum.assurance.domain.AssuranceModel.IdentityRecord;
import com.continuum.assurance.domain.AssuranceModel.Issue;
import org.junit.jupiter.api.Test;

class PopulationParserTest {

  private static final String HR_HEADER =
      "employee_id,employment_status,start_date,end_date,source_record_id\n";
  private static final String ID_HEADER =
      "provider,account_id,employee_ref,account_status,privileged,role,source_record_id\n";

  private static boolean has(java.util.List<Issue> issues, String code, int row) {
    return issues.stream().anyMatch(i -> i.code().equals(code) && i.row() == row);
  }

  @Test
  void validHrRowsAreParsedInCanonicalForm() {
    var p =
        PopulationParser.hr(
            HR_HEADER
                + "E1,active,2020-01-15,,H-1\n"
                + "E2,TERMINATED,2019-05-01,2026-08-31,H-2\n");
    assertThat(p.issues()).isEmpty();
    assertThat(p.records()).hasSize(2);
    HrRecord e1 = p.records().get(0);
    assertThat(e1.status()).isEqualTo("ACTIVE");
    assertThat(e1.endDate()).isNull();
    assertThat(p.records().get(1).endDate()).hasToString("2026-08-31");
  }

  @Test
  void everyRejectedHrRowIsReportedWithItsRowNumber() {
    var p =
        PopulationParser.hr(
            HR_HEADER
                + "E1,ACTIVE,2020-01-15,,H-1\n" // row 2 fine
                + ",ACTIVE,2020-01-15,,H-2\n" // row 3 missing id
                + "E3,GONE,2020-01-15,,H-3\n" // row 4 bad status
                + "E4,ACTIVE,15/01/2020,,H-4\n" // row 5 bad date
                + "E5,TERMINATED,2020-01-15,2019-01-01,H-5\n"); // row 6 end before start
    assertThat(p.records()).extracting(HrRecord::employeeId).containsExactly("E1");
    assertThat(has(p.issues(), "MISSING_REQUIRED", 3)).isTrue();
    assertThat(has(p.issues(), "INVALID_VALUE", 4)).isTrue();
    assertThat(has(p.issues(), "INVALID_DATE", 5)).isTrue();
    assertThat(has(p.issues(), "END_BEFORE_START", 6)).isTrue();
    assertThat(p.issues()).allMatch(Issue::blocking);
    assertThat(p.rowsTotal()).isEqualTo(5);
  }

  @Test
  void identicalDuplicatesCollapseButConflictingDuplicatesAreAllRejected() {
    var p =
        PopulationParser.hr(
            HR_HEADER
                + "E1,ACTIVE,2020-01-15,,H-1\n"
                + "E1,ACTIVE,2020-01-15,,H-1\n" // identical: warning only
                + "E2,ACTIVE,2020-01-15,,H-2\n"
                + "E2,TERMINATED,2020-01-15,2026-01-01,H-2\n"); // conflicting
    assertThat(p.records()).extracting(HrRecord::employeeId).containsExactly("E1");
    assertThat(has(p.issues(), "DUPLICATE_IDENTICAL", 3)).isTrue();
    assertThat(p.issues().stream().filter(i -> i.code().equals("DUPLICATE_IDENTICAL")))
        .noneMatch(Issue::blocking);
    assertThat(has(p.issues(), "CONFLICTING_RECORDS", 4)).isTrue();
    assertThat(has(p.issues(), "CONFLICTING_RECORDS", 5)).isTrue();
  }

  @Test
  void identityDoesNotAssumeOneAccountPerEmployeeNorUniqueAccountIds() {
    var p =
        PopulationParser.identity(
            ID_HEADER
                + "aws,admin,E1,ENABLED,true,root,I-1\n"
                + "gcp,admin,E1,ENABLED,true,owner,I-2\n" // same account id, other provider
                + "aws,ops,E1,ENABLED,true,power,I-3\n"); // same employee, second AWS account
    assertThat(p.issues()).isEmpty();
    assertThat(p.records())
        .extracting(IdentityRecord::key)
        .containsExactly("aws|admin", "gcp|admin", "aws|ops");
  }

  @Test
  void identityValidationCoversEveryDocumentedFailure() {
    var p =
        PopulationParser.identity(
            ID_HEADER
                + "aws,a1,E1,ENABLED,true,,I-1\n" // 2 fine, role optional
                + "aws,a2,,ENABLED,true,,I-2\n" // 3 no employee ref: accepted, PA-04 will flag it
                + "aws,a3,E1,MAYBE,true,,I-3\n" // 4 bad status
                + "aws,a4,E1,ENABLED,yes,,I-4\n" // 5 bad flag
                + ",a5,E1,ENABLED,true,,I-5\n" // 6 missing provider
                + "aws,a1,E9,ENABLED,true,,I-6\n"); // 7 conflicts with row 2
    assertThat(p.records()).extracting(IdentityRecord::accountId).containsExactly("a2");
    assertThat(has(p.issues(), "INVALID_VALUE", 4)).isTrue();
    assertThat(has(p.issues(), "INVALID_VALUE", 5)).isTrue();
    assertThat(has(p.issues(), "MISSING_REQUIRED", 6)).isTrue();
    assertThat(has(p.issues(), "CONFLICTING_RECORDS", 2)).isTrue();
    assertThat(has(p.issues(), "CONFLICTING_RECORDS", 7)).isTrue();
    assertThat(p.records().get(0).employeeRef()).isNull();
  }

  @Test
  void fileLevelProblemsRefuseTheWholeFile() {
    assertThatThrownBy(() -> PopulationParser.hr(""))
        .isInstanceOfSatisfying(
            AssuranceInputException.class, e -> assertThat(e.code()).isEqualTo("CSV_EMPTY"));
    assertThatThrownBy(() -> PopulationParser.hr("employee_id,start_date\nE1,2020-01-01\n"))
        .isInstanceOfSatisfying(
            AssuranceInputException.class,
            e -> assertThat(e.code()).isEqualTo("CSV_MISSING_COLUMN"));
    assertThatThrownBy(
            () -> PopulationParser.hr(HR_HEADER.trim() + ",salary\nE1,ACTIVE,2020-01-01,,H,100\n"))
        .isInstanceOfSatisfying(
            AssuranceInputException.class,
            e -> assertThat(e.code()).isEqualTo("CSV_UNKNOWN_COLUMN"));
    assertThatThrownBy(() -> PopulationParser.hr(HR_HEADER + "E1,\"ACTIVE,2020-01-01,,H\n"))
        .isInstanceOfSatisfying(
            AssuranceInputException.class, e -> assertThat(e.code()).isEqualTo("CSV_MALFORMED"));
  }

  @Test
  void quotedFieldsBomAndCrlfAreHandled() {
    var p =
        PopulationParser.identity(
            "﻿"
                + ID_HEADER.replace("\n", "\r\n")
                + "aws,\"svc,admin\",E1,ENABLED,true,\"Root \"\"Admin\"\"\",I-1\r\n");
    assertThat(p.issues()).isEmpty();
    assertThat(p.records().get(0).accountId()).isEqualTo("svc,admin");
    assertThat(p.records().get(0).role()).isEqualTo("Root \"Admin\"");
  }

  @Test
  void anOversizedFieldIsRejectedNotTruncated() {
    var p = PopulationParser.hr(HR_HEADER + "E" + "9".repeat(300) + ",ACTIVE,2020-01-01,,H-1\n");
    assertThat(p.records()).isEmpty();
    assertThat(has(p.issues(), "VALUE_TOO_LONG", 2)).isTrue();
  }
}
