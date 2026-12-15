package com.continuum.assurance.app;

import com.continuum.assurance.AssuranceProperties;
import com.continuum.assurance.persistence.AssuranceRepository;
import com.continuum.assurance.persistence.AssuranceRepository.VaultRow;
import com.continuum.platform.secret.SecretBox;
import com.continuum.platform.secret.SecretProvider;
import com.continuum.platform.secret.SecretVersion;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Service;

/**
 * The personal-data boundary of the assurance module.
 *
 * <p>Account and employee identifiers never reach a derived or signed record. Those records hold an
 * opaque random token. The identifier is kept only here: sealed with the platform's authenticated
 * encryption (SecretBox, bound to tenant and token) next to a keyed lookup value (HMAC-SHA256, so
 * an identifier can be found again without being stored in the clear). Erasing a subject deletes
 * its vault entry through the controlled erasure function; every token then stays unresolvable for
 * good and the signed records, which only ever held the token, are unchanged and still verify.
 *
 * <p>Fails closed: without the key, nothing is tokenised and nothing is stored.
 */
@Service
public class SubjectVault {

  public static final String ERASED = "[erased subject]";
  private static final Pattern TOKEN = Pattern.compile("~S:([a-z2-7]{26})~");
  private static final String ALPHABET = "abcdefghijklmnopqrstuvwxyz234567";
  private static final byte[] LOOKUP_LABEL =
      "continuum.assurance.subject-lookup.v1".getBytes(StandardCharsets.UTF_8);
  private static final byte[] CONTENT_LABEL =
      "continuum.assurance.content-hash.v1".getBytes(StandardCharsets.UTF_8);

  private final AssuranceRepository repository;
  private final SecretBox box;
  private final SecretProvider secrets;
  private final AssuranceProperties properties;
  private final Clock clock;
  private final SecureRandom random = new SecureRandom();

  public SubjectVault(
      AssuranceRepository repository,
      SecretBox box,
      SecretProvider secrets,
      AssuranceProperties properties,
      Clock clock) {
    this.repository = repository;
    this.box = box;
    this.secrets = secrets;
    this.properties = properties;
    this.clock = clock;
  }

  // ------------------------------------------------------------------------------------ tokens

  /** The token of each identifier, created on first use. Blank identifiers are skipped. */
  public Map<String, String> tokensFor(UUID tenant, Collection<String> identifiers) {
    Set<String> ids = new TreeSet<>();
    for (String id : identifiers) {
      if (id != null && !id.isBlank()) {
        ids.add(id);
      }
    }
    Map<String, String> out = new LinkedHashMap<>();
    if (ids.isEmpty()) {
      return out;
    }
    requireKey();
    Map<String, List<byte[]>> lookupsById = new HashMap<>();
    List<byte[]> all = new ArrayList<>();
    for (String id : ids) {
      List<byte[]> l = lookups(tenant, id);
      lookupsById.put(id, l);
      all.addAll(l);
    }
    Map<String, String> tokenByLookup = new HashMap<>();
    for (VaultRow r : repository.vaultByLookups(all)) {
      tokenByLookup.put(java.util.HexFormat.of().formatHex(r.lookup()), r.token());
    }
    for (String id : ids) {
      String found = null;
      for (byte[] l : lookupsById.get(id)) {
        found = tokenByLookup.get(java.util.HexFormat.of().formatHex(l));
        if (found != null) {
          break;
        }
      }
      if (found == null) {
        found = create(tenant, id, lookupsById.get(id).get(0));
      }
      out.put(id, found);
    }
    return out;
  }

  private String create(UUID tenant, String identifier, byte[] currentLookup) {
    String token = newToken();
    byte[] sealed =
        box.seal(
            properties.evidenceKeyRef(),
            tenant,
            identifier.getBytes(StandardCharsets.UTF_8),
            aad(tenant, token));
    if (repository.vaultInsert(token, currentLookup, sealed, clock.instant())) {
      return token;
    }
    // Another transaction created the same subject first: use its token.
    List<VaultRow> existing = repository.vaultByLookups(List.of(currentLookup));
    if (existing.isEmpty()) {
      throw new IllegalStateException("The subject vault entry could not be created");
    }
    return existing.get(0).token();
  }

  /** Token to identifier for every token that is still resolvable. Erased tokens are absent. */
  public Map<String, String> resolve(UUID tenant, Collection<String> tokens) {
    Map<String, String> out = new HashMap<>();
    if (tokens.isEmpty()) {
      return out;
    }
    requireKey();
    for (VaultRow r : repository.vaultByTokens(tokens)) {
      try {
        byte[] plain =
            box.open(properties.evidenceKeyRef(), tenant, r.sealed(), aad(tenant, r.token()));
        out.put(r.token(), new String(plain, StandardCharsets.UTF_8));
      } catch (RuntimeException e) {
        // An entry that cannot be opened is treated as erased: never show a wrong identifier.
      }
    }
    return out;
  }

  // ---------------------------------------------------------------------------------- text

  /** Replaces each known identifier in the text by its token (whole identifiers only). */
  public static String protect(String text, Map<String, String> tokenById) {
    if (text == null || text.isEmpty() || tokenById.isEmpty()) {
      return text;
    }
    String out = text;
    List<String> ids = new ArrayList<>(tokenById.keySet());
    ids.sort(
        Comparator.comparingInt(String::length)
            .reversed()
            .thenComparing(Comparator.naturalOrder()));
    for (String id : ids) {
      String rep = Matcher.quoteReplacement("~S:" + tokenById.get(id) + "~");
      out = replaceWhole(out, id, rep);
      String esc = jsonEscape(id);
      if (!esc.equals(id)) {
        out = replaceWhole(out, esc, rep);
      }
    }
    return out;
  }

  private static String replaceWhole(String text, String id, String replacement) {
    // A full stop ends the identifier when nothing identifier-like follows it ("see ops-1."), but
    // continues it inside a longer one ("jo.smith@x.test").
    Pattern p =
        Pattern.compile(
            "(?<![A-Za-z0-9_@-])(?<![A-Za-z0-9_@-]\\.)"
                + Pattern.quote(id)
                + "(?![A-Za-z0-9_@-])(?!\\.[A-Za-z0-9_@-])");
    return p.matcher(text).replaceAll(replacement);
  }

  /** The identifier for a stored token; a token that was erased is shown as {@link #ERASED}. */
  public String reveal(UUID tenant, String text) {
    if (text == null || text.indexOf("~S:") < 0) {
      return text;
    }
    Set<String> tokens = new TreeSet<>();
    Matcher m = TOKEN.matcher(text);
    while (m.find()) {
      tokens.add(m.group(1));
    }
    Map<String, String> known = resolve(tenant, tokens);
    StringBuilder sb = new StringBuilder();
    m = TOKEN.matcher(text);
    while (m.find()) {
      String v = known.get(m.group(1));
      m.appendReplacement(sb, Matcher.quoteReplacement(v == null ? ERASED : v));
    }
    m.appendTail(sb);
    return sb.toString();
  }

  /** Reveals tokens in any of the given texts using a single vault lookup. */
  public static final class Revealer {
    private final Map<String, String> known;

    private Revealer(Map<String, String> known) {
      this.known = known;
    }

    /** Plain text: tokens become identifiers, erased tokens become {@link #ERASED}. */
    public String text(String text) {
      return replace(text, false);
    }

    /** Text that is JSON: identifiers are escaped so the document stays valid. */
    public String json(String text) {
      return replace(text, true);
    }

    private String replace(String text, boolean escape) {
      if (text == null || text.indexOf("~S:") < 0) {
        return text;
      }
      Matcher m = TOKEN.matcher(text);
      StringBuilder sb = new StringBuilder();
      while (m.find()) {
        String v = known.get(m.group(1));
        String r = v == null ? ERASED : escape ? jsonEscape(v) : v;
        m.appendReplacement(sb, Matcher.quoteReplacement(r));
      }
      m.appendTail(sb);
      return sb.toString();
    }
  }

  public Revealer revealer(UUID tenant, Collection<String> texts) {
    Set<String> tokens = new TreeSet<>();
    for (String t : texts) {
      if (t != null && t.indexOf("~S:") >= 0) {
        Matcher m = TOKEN.matcher(t);
        while (m.find()) {
          tokens.add(m.group(1));
        }
      }
    }
    return new Revealer(tokens.isEmpty() ? Map.of() : resolve(tenant, tokens));
  }

  /** True when the stored text refers to a token that no longer resolves. */
  public boolean hasErased(UUID tenant, Collection<String> texts) {
    Set<String> tokens = new TreeSet<>();
    for (String t : texts) {
      if (t != null) {
        Matcher m = TOKEN.matcher(t);
        while (m.find()) {
          tokens.add(m.group(1));
        }
      }
    }
    return !tokens.isEmpty() && resolve(tenant, tokens).size() < tokens.size();
  }

  static String jsonEscape(String v) {
    StringBuilder sb = new StringBuilder();
    for (char c : v.toCharArray()) {
      if (c == '"') {
        sb.append("\\\"");
      } else if (c == '\\') {
        sb.append("\\\\");
      } else if (c == '\n') {
        sb.append("\\n");
      } else if (c == '\r') {
        sb.append("\\r");
      } else if (c == '\t') {
        sb.append("\\t");
      } else if (c < 0x20) {
        sb.append(String.format("\\u%04x", (int) c));
      } else {
        sb.append(c);
      }
    }
    return sb.toString();
  }

  /** Bare token (as stored in an identifier column) to identifier, or null when erased. */
  public String revealToken(UUID tenant, String stored) {
    if (stored == null) {
      return null;
    }
    Matcher m = TOKEN.matcher(stored);
    if (!m.matches()) {
      return stored;
    }
    return resolve(tenant, Set.of(m.group(1))).get(m.group(1));
  }

  /** Wraps a token the way it is stored in a derived record. */
  public static String stored(String token) {
    return "~S:" + token + "~";
  }

  // ---------------------------------------------------------------------- keyed lookup/hash

  /** Lookup values of an identifier under every available key version, newest first. */
  public List<byte[]> lookups(UUID tenant, String identifier) {
    List<byte[]> out = new ArrayList<>();
    for (SecretVersion v : secrets.versions(properties.evidenceKeyRef())) {
      out.add(
          hmac(
              hmac(v.value(), LOOKUP_LABEL),
              (tenant + "|" + identifier).getBytes(StandardCharsets.UTF_8)));
    }
    if (out.isEmpty()) {
      throw new IllegalStateException("The evidence encryption key is not configured");
    }
    return out;
  }

  public List<byte[]> lookupsOf(UUID tenant, Collection<String> identifiers) {
    List<byte[]> out = new ArrayList<>();
    for (String id : identifiers) {
      out.addAll(lookups(tenant, id));
    }
    return out;
  }

  /**
   * Keyed hash of a submitted document. A plain hash of a small document with a guessable
   * identifier could be confirmed by guessing; the key makes that impossible without it.
   */
  public byte[] contentHash(UUID tenant, String content) {
    SecretVersion v =
        secrets
            .current(properties.evidenceKeyRef())
            .orElseThrow(
                () -> new IllegalStateException("The evidence encryption key is not configured"));
    return hmac(
        hmac(v.value(), CONTENT_LABEL), (tenant + "|" + content).getBytes(StandardCharsets.UTF_8));
  }

  // ------------------------------------------------------------------------------- helpers

  private void requireKey() {
    if (!box.available(properties.evidenceKeyRef())) {
      throw new IllegalStateException("The evidence encryption key is not configured");
    }
  }

  private static String aad(UUID tenant, String token) {
    return "assurance.subject:" + tenant + ":" + token;
  }

  private String newToken() {
    byte[] b = new byte[16];
    random.nextBytes(b);
    StringBuilder sb = new StringBuilder(26);
    int buffer = 0;
    int bits = 0;
    for (byte x : b) {
      buffer = (buffer << 8) | (x & 0xff);
      bits += 8;
      while (bits >= 5) {
        sb.append(ALPHABET.charAt((buffer >> (bits - 5)) & 31));
        bits -= 5;
      }
    }
    if (bits > 0) {
      sb.append(ALPHABET.charAt((buffer << (5 - bits)) & 31));
    }
    return sb.toString();
  }

  private static byte[] hmac(byte[] key, byte[] data) {
    try {
      Mac mac = Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec(key, "HmacSHA256"));
      return mac.doFinal(data);
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("HMAC-SHA256 is unavailable", e);
    }
  }
}
