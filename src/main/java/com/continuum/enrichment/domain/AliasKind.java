package com.continuum.enrichment.domain;

/**
 * What an alias stands for. The model sees aliases only, never internal identifiers; the alias map
 * that resolves them is stored with the package and never sent.
 */
public enum AliasKind {
  N("FINDING"),
  I("INVESTIGATION"),
  A("ACTION"),
  R("VERIFICATION_REQUIREMENT"),
  V("VERIFICATION_RESULT"),
  O("OUTCOME"),
  F("FACT"),
  E("EVIDENCE"),
  X("ENTITY"),
  /** An item of a finished assurance run (a test result, claim, finding, evidence reference). */
  T("ASSURANCE_ITEM");

  private final String itemType;

  AliasKind(String itemType) {
    this.itemType = itemType;
  }

  public String itemType() {
    return itemType;
  }

  public static AliasKind ofAlias(String alias) {
    return valueOf(alias.substring(0, 1));
  }
}
