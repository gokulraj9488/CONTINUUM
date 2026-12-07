package com.continuum.assurance;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Independent assurance (continuum.assurance.*).
 *
 * <p>{@code evidenceKeyRef} names the versioned key (in the secret store, like every other key)
 * that seals evidence bytes. A missing key makes evidence upload fail closed; nothing is ever
 * stored unencrypted.
 */
@ConfigurationProperties(prefix = "continuum.assurance")
public record AssuranceProperties(
    @DefaultValue("assuranceevidence") String evidenceKeyRef,
    @DefaultValue("5242880") long maxEvidenceBytes,
    @DefaultValue("35") int hrMaxAgeDays,
    @DefaultValue("35") int identityMaxAgeDays,
    @DefaultValue("365") int defaultRetentionDays) {}
