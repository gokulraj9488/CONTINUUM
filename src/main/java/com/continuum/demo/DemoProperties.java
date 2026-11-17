package com.continuum.demo;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The self-service reviewer demonstration (docs/DEMO_GUIDE.md). Off unless {@code
 * continuum.demo.enabled=true}, which is only ever set on a dedicated demonstration deployment:
 * {@link DemoGuard} refuses to start when it is combined with the production profile or with an
 * organisation's identity provider.
 *
 * @param issuer the issuer of demonstration tokens; every sandbox tenant is bound to it and to
 *     nothing else
 * @param audience the audience put in demonstration tokens (null: none)
 * @param signingKeyRef secret reference of the demonstration signing key (base64 PKCS#8 RSA private
 *     key); the API must trust the matching public key
 * @param sandboxTtl how long a visitor's sandbox and its tokens are valid
 * @param maxSandboxes sandboxes this process will create before it refuses more (the demonstration
 *     database is reset with the deployment)
 * @param maxCreatesPerHour sandboxes created per hour across all visitors
 * @param maxConcurrentSeeding sandboxes being seeded at the same time
 * @param warmPoolSize sandboxes seeded ahead in the background, so that starting is immediate (0:
 *     every sandbox is seeded when a visitor asks, which takes several seconds)
 * @param provisioner the {@code continuum_provisioner} login, whose only privilege is creating a
 *     tenant
 */
@ConfigurationProperties("continuum.demo")
public record DemoProperties(
    @DefaultValue("false") boolean enabled,
    @DefaultValue("continuum-demo") String issuer,
    String audience,
    @DefaultValue("demo-signing") String signingKeyRef,
    @DefaultValue("2h") Duration sandboxTtl,
    @DefaultValue("200") int maxSandboxes,
    @DefaultValue("60") int maxCreatesPerHour,
    @DefaultValue("2") int maxConcurrentSeeding,
    @DefaultValue("0") int warmPoolSize,
    @DefaultValue Provisioner provisioner) {

  public record Provisioner(String url, String username, String password) {
    @Override
    public String toString() {
      return "Provisioner[url=" + url + ", username=" + username + ", password=***]";
    }
  }
}
