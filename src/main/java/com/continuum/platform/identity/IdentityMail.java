package com.continuum.platform.identity;

import com.continuum.platform.secret.SecretProvider;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Properties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.env.Environment;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.stereotype.Component;

/**
 * E-mail for verification, password reset and invitations. Three modes:
 *
 * <ul>
 *   <li>{@code disabled} (default): nothing is sent. Invitation links are shown to the inviting
 *       administrator; password resets are administrator-initiated; self-service registration
 *       cannot complete (it needs a verified address). Never pretends that a message was sent.
 *   <li>{@code smtp}: sent through the configured server; the password comes from the secret store.
 *   <li>{@code capture}: kept in memory for automated tests; refused under the {@code prod}
 *       profile.
 * </ul>
 *
 * Message bodies are never logged: they contain single-use links.
 */
@Component
@ConditionalOnProperty(prefix = "continuum.identity", name = "enabled", havingValue = "true")
public final class IdentityMail {

  private static final Logger log = LoggerFactory.getLogger(IdentityMail.class);

  public record Message(String to, String subject, String body) {}

  private final String mode;
  private final String from;
  private final JavaMailSenderImpl smtp;
  private final List<Message> captured = Collections.synchronizedList(new ArrayList<>());

  public IdentityMail(IdentityProperties properties, SecretProvider secrets, Environment env) {
    IdentityProperties.Mail m = properties.mail();
    this.mode = m.mode() == null ? "disabled" : m.mode();
    this.from = m.from();
    switch (mode) {
      case "disabled" -> this.smtp = null;
      case "capture" -> {
        if (java.util.Arrays.asList(env.getActiveProfiles()).contains("prod")) {
          throw new IllegalStateException(
              "continuum.identity.mail.mode=capture is refused in prod");
        }
        this.smtp = null;
      }
      case "smtp" -> {
        if (m.host() == null || m.host().isBlank() || from == null || from.isBlank()) {
          throw new IllegalStateException("smtp mail needs continuum.identity.mail.host and from");
        }
        JavaMailSenderImpl s = new JavaMailSenderImpl();
        s.setHost(m.host());
        s.setPort(m.port());
        s.setDefaultEncoding(StandardCharsets.UTF_8.name());
        if (m.username() != null && !m.username().isBlank()) {
          s.setUsername(m.username());
          String password =
              secrets
                  .current(m.passwordRef())
                  .map(v -> new String(v.value(), StandardCharsets.UTF_8))
                  .orElseThrow(
                      () ->
                          new IllegalStateException("No SMTP password under the secret reference"));
          s.setPassword(password);
        }
        Properties p = s.getJavaMailProperties();
        p.put("mail.smtp.auth", String.valueOf(m.username() != null && !m.username().isBlank()));
        p.put("mail.smtp.starttls.enable", String.valueOf(m.startTls()));
        p.put("mail.smtp.starttls.required", String.valueOf(m.startTls()));
        p.put("mail.smtp.connectiontimeout", "10000");
        p.put("mail.smtp.timeout", "10000");
        this.smtp = s;
      }
      default ->
          throw new IllegalStateException(
              "continuum.identity.mail.mode must be disabled, smtp or capture");
    }
  }

  /** Whether messages actually reach people. */
  public boolean delivers() {
    return "smtp".equals(mode) || "capture".equals(mode);
  }

  public String mode() {
    return mode;
  }

  /** Sends when delivery is configured; returns whether the message left. */
  public boolean send(String to, String subject, String body) {
    switch (mode) {
      case "capture" -> {
        captured.add(new Message(to, subject, body));
        return true;
      }
      case "smtp" -> {
        try {
          SimpleMailMessage msg = new SimpleMailMessage();
          msg.setFrom(from);
          msg.setTo(to);
          msg.setSubject(subject);
          msg.setText(body);
          smtp.send(msg);
          return true;
        } catch (RuntimeException e) {
          log.warn("Identity e-mail could not be sent: {}", e.getClass().getSimpleName());
          return false;
        }
      }
      default -> {
        return false;
      }
    }
  }

  /** Messages kept in capture mode (tests only). */
  public List<Message> captured() {
    return List.copyOf(captured);
  }
}
