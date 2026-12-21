package com.continuum.platform.identity;

import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Product identity (continuum.identity.*). Off by default: the public reviewer demonstration never
 * enables it (IdentityGuard refuses the combination with continuum.demo.enabled).
 */
@ConfigurationProperties(prefix = "continuum.identity")
public record IdentityProperties(
    @DefaultValue("false") boolean enabled,
    /** The issuer of CONTINUUM access tokens; also the issuer of every product tenant mapping. */
    @DefaultValue("continuum-product") String issuer,
    @DefaultValue("continuum-api") String audience,
    @DefaultValue("5m") Duration accessTokenTtl,
    @DefaultValue("30m") Duration sessionIdleTimeout,
    @DefaultValue("12h") Duration sessionAbsoluteTimeout,
    /** At most this long between a session revocation and the refusal of its access tokens. */
    @DefaultValue("15s") Duration revocationCacheTtl,
    /** Secret reference of the ES256 (P-256, PKCS#8) key that signs access tokens; versioned. */
    @DefaultValue("identitytoken") String tokenSigningKeyRef,
    /** Secret reference of the AES-256 key that seals TOTP seeds. */
    @DefaultValue("identitymfa") String mfaKeyRef,
    /** Secret reference of the shared key the console presents on every identity call. */
    @DefaultValue("identityconsole") String consoleKeyRef,
    /** Whether anyone may register an account (otherwise: invitation only). */
    @DefaultValue("false") boolean selfSignup,
    /** Whether any active user may create an organisation (otherwise: platform administrators). */
    @DefaultValue("false") boolean selfServiceOrganisations,
    /**
     * Identifiers (slugs) of the organisations a platform administrator may archive. Empty by
     * default: nothing can be archived until the operator names exactly which organisation may be.
     */
    @DefaultValue List<String> archivableOrganisations,
    /** Public base URL of the console, used in links sent by e-mail. */
    @DefaultValue("http://localhost:3100") String publicBaseUrl,
    @DefaultValue Lockout lockout,
    @DefaultValue Mail mail,
    @DefaultValue Database database,
    @DefaultValue Database provisioner,
    @DefaultValue Bootstrap bootstrap,
    @DefaultValue List<OidcProvider> oidc) {

  public record Lockout(
      @DefaultValue("10") int maxFailuresPerAccount,
      @DefaultValue("30") int maxFailuresPerAddress,
      @DefaultValue("15m") Duration window) {}

  /** mode: disabled (no e-mail; links are shown to administrators), smtp, or capture (tests). */
  public record Mail(
      @DefaultValue("disabled") String mode,
      String from,
      String host,
      @DefaultValue("587") int port,
      String username,
      String passwordRef,
      @DefaultValue("true") boolean startTls) {}

  public record Database(
      String url, String username, String password, @DefaultValue("4") int maximumPoolSize) {
    @Override
    public String toString() {
      return "Database[url=" + url + ", username=" + username + ", password=***]";
    }
  }

  /** The first platform administrator, created once at startup when no account exists. */
  public record Bootstrap(String email, String displayName, String passwordRef) {}

  /**
   * A federated sign-in provider. kind: entra, google or generic. For Entra, issuer is
   * https://login.microsoftonline.com/{tenant}/v2.0; for Google, https://accounts.google.com.
   */
  public record OidcProvider(
      String id,
      @DefaultValue("generic") String kind,
      String displayName,
      String issuer,
      String clientId,
      String clientSecretRef,
      @DefaultValue({"openid", "email", "profile"}) List<String> scopes,
      /** Only these e-mail domains may sign in (empty: any). */
      @DefaultValue List<String> allowedDomains,
      /** Trust the provider's e-mail as verified even without email_verified (Entra). */
      @DefaultValue("false") boolean trustEmail) {}
}
