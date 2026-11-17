package com.continuum.trust.app;

import java.util.List;

/**
 * A signing backend. It signs a SHA-256 digest with ECDSA P-256 and returns the DER signature; the
 * private key never leaves the backend (the secret store in process, or AWS KMS).
 */
public interface RecordSigner {

  /** A key this backend can sign with: its reference and DER (X.509) public key. */
  record KeyMaterial(String backend, String keyReference, byte[] publicKey, int order) {}

  String backend();

  /** The keys the backend holds, newest (the one to sign with) last. */
  List<KeyMaterial> keys();

  /** Signs a 32-byte SHA-256 digest with the referenced key; returns a DER ECDSA signature. */
  byte[] signDigest(String keyReference, byte[] digest);
}
