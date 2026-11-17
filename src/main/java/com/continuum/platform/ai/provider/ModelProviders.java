package com.continuum.platform.ai.provider;

import com.continuum.platform.ai.AiProperties;
import com.continuum.platform.secret.SecretProvider;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * The registry of provider adapters, built once from the platform configuration. The concrete
 * adapters are package-private; only the model gateway obtains a provider from here (ArchUnit rule
 * A8). Additional {@link ModelProvider} beans (a second stub in tests) are registered by id.
 */
@Component
public final class ModelProviders {

  private final Map<String, ModelProvider> byId = new LinkedHashMap<>();

  public ModelProviders(
      AiProperties properties,
      SecretProvider secrets,
      JsonMapper json,
      org.springframework.beans.factory.ObjectProvider<ModelProvider> additional) {
    AiProperties.Providers p = properties.providers();
    if (p.gemini().configured()) {
      register(
          new GeminiModelProvider(
              ModelHttpClient.hosted(p.gemini().baseUrl()),
              secrets,
              p.gemini().keyRef(),
              p.gemini().apiVersion(),
              p.gemini().disableRequestLogging(),
              json));
    }
    if (p.groq().configured()) {
      register(
          new GroqModelProvider(
              ModelHttpClient.hosted(p.groq().baseUrl()), secrets, p.groq().keyRef(), json));
    }
    if (p.openai().configured()) {
      register(
          new OpenAiModelProvider(
              ModelHttpClient.hosted(p.openai().baseUrl()), secrets, p.openai().keyRef(), json));
    }
    if (p.anthropic().configured()) {
      register(
          new AnthropicModelProvider(
              ModelHttpClient.hosted(p.anthropic().baseUrl()),
              secrets,
              p.anthropic().keyRef(),
              json));
    }
    if (p.ollama().configured()) {
      register(new OllamaModelProvider(ModelHttpClient.local(p.ollama().baseUrl()), json));
    }
    if (p.stub().enabled()) {
      register(new StubModelProvider("stub"));
    }
    additional.orderedStream().forEach(this::register);
  }

  private void register(ModelProvider provider) {
    if (byId.put(provider.id(), provider) != null) {
      throw new IllegalStateException("two model providers with id " + provider.id());
    }
  }

  public Optional<ModelProvider> get(String id) {
    return Optional.ofNullable(byId.get(id));
  }

  public Set<String> ids() {
    return Set.copyOf(byId.keySet());
  }

  /** The stub with this id, when it is registered (tests and the demonstration drive it). */
  public Optional<StubModelProvider> stub(String id) {
    return get(id).filter(StubModelProvider.class::isInstance).map(StubModelProvider.class::cast);
  }
}
