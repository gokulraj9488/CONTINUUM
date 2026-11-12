package com.continuum.platform.secret;

/** One version of a secret. The value is never printed. */
public record SecretVersion(int version, byte[] value) {

  public SecretVersion {
    if (version <= 0 || value == null || value.length == 0) {
      throw new IllegalArgumentException("a secret needs a positive version and a value");
    }
  }

  @Override
  public String toString() {
    return "SecretVersion[version=" + version + ", value=***]";
  }
}
