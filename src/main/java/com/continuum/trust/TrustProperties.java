package com.continuum.trust;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Record signing (continuum.trust.*).
 *
 * <p>backend LOCAL: the private keys are the versions of the secret reference {@code local-key-ref}
 * (PKCS#8 P-256); the highest version signs, older versions stay valid for verification. Used in
 * development, tests and the reviewer demonstration. backend AWS_KMS: the key never leaves AWS KMS
 * ({@code kms-key-id}, key spec ECC_NIST_P256, usage SIGN_VERIFY); the host's instance role needs
 * kms:Sign and kms:GetPublicKey on that key only.
 */
@ConfigurationProperties(prefix = "continuum.trust")
public record TrustProperties(
    @DefaultValue("true") boolean enabled,
    @DefaultValue("LOCAL") String backend,
    @DefaultValue("trustsigning") String localKeyRef,
    String kmsKeyId,
    String kmsRegion) {}
