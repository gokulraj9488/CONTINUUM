package com.continuum.memory;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Retained memory evidence (continuum.memory.evidence.*; FR-M-11, ADR-026).
 *
 * <p>{@code keyRef} names the versioned key that seals the bytes. By default it is the same key as
 * assurance evidence ({@code assuranceevidence}), so a deployment needs no new secret; the
 * associated data of every sealed blob names memory evidence, its tenant, id and digest, so a blob
 * cannot be moved between the two stores or between rows. A missing key makes upload fail closed.
 * {@code maxBytes} caps one item (4 MiB by default; the API carries it base64-encoded in JSON).
 */
@ConfigurationProperties(prefix = "continuum.memory.evidence")
public record MemoryEvidenceProperties(
    @DefaultValue("assuranceevidence") String keyRef, @DefaultValue("4194304") long maxBytes) {}
