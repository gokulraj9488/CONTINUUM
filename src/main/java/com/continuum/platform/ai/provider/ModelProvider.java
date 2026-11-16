package com.continuum.platform.ai.provider;

/**
 * A model provider adapter. Adapters know nothing about tenants, the database or domain types: they
 * turn a {@link ProviderRequest} into the provider's own HTTP request and the provider's response
 * into a {@link ProviderResponse}, or throw a {@link ProviderFailure}. Only the model gateway calls
 * them.
 */
public interface ModelProvider {

  /** Stable provider id, for example {@code gemini}, {@code groq}, {@code ollama}, {@code stub}. */
  String id();

  /** True for a provider reached over the network outside the host (keys, terms and residency). */
  boolean hosted();

  ProviderResponse generate(ProviderRequest request) throws ProviderFailure;
}
