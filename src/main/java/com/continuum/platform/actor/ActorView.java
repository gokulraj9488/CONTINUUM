package com.continuum.platform.actor;

import java.util.List;
import java.util.UUID;

/** An actor with its roles and source-system grants. */
public record ActorView(
    UUID id,
    ActorType type,
    String subject,
    String displayName,
    List<String> roles,
    List<String> sourceSystemGrants) {}
