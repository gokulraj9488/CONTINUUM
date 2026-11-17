package com.continuum.platform.secret;

import java.security.AlgorithmParameters;
import java.security.KeyFactory;
import java.security.KeyPairGenerator;
import java.security.interfaces.ECPrivateKey;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.ECPoint;
import java.security.spec.ECPublicKeySpec;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import org.bouncycastle.jce.ECNamedCurveTable;
import org.bouncycastle.jce.spec.ECNamedCurveParameterSpec;

/** ECDSA P-256 key helpers (access tokens and record signatures). */
public final class EcKeys {

  private EcKeys() {}

  public static ECPrivateKey privateKey(byte[] pkcs8) {
    try {
      return (ECPrivateKey)
          KeyFactory.getInstance("EC").generatePrivate(new PKCS8EncodedKeySpec(pkcs8));
    } catch (Exception e) {
      throw new IllegalStateException("The key is not a PKCS#8 P-256 private key", e);
    }
  }

  public static ECPublicKey publicKey(byte[] spki) {
    try {
      return (ECPublicKey)
          KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(spki));
    } catch (Exception e) {
      throw new IllegalStateException("The key is not an X.509 P-256 public key", e);
    }
  }

  /** Derives the public point Q = d·G of a P-256 private key. */
  public static ECPublicKey publicOf(ECPrivateKey key) {
    try {
      AlgorithmParameters params = AlgorithmParameters.getInstance("EC");
      params.init(new ECGenParameterSpec("secp256r1"));
      ECParameterSpec spec = params.getParameterSpec(ECParameterSpec.class);
      ECNamedCurveParameterSpec bc = ECNamedCurveTable.getParameterSpec("secp256r1");
      org.bouncycastle.math.ec.ECPoint q = bc.getG().multiply(key.getS()).normalize();
      ECPoint point =
          new ECPoint(q.getAffineXCoord().toBigInteger(), q.getAffineYCoord().toBigInteger());
      return (ECPublicKey)
          KeyFactory.getInstance("EC").generatePublic(new ECPublicKeySpec(point, spec));
    } catch (Exception e) {
      throw new IllegalStateException("Could not derive the public key", e);
    }
  }

  /** A new P-256 key pair; the private key in PKCS#8 (tests and local development). */
  public static java.security.KeyPair generate() {
    try {
      KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
      g.initialize(new ECGenParameterSpec("secp256r1"));
      return g.generateKeyPair();
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }
}
