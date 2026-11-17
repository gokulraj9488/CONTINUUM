package com.continuum.enrichment.domain;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Prepares untrusted text for a context package (sections 7.5 and 7.6): control characters are
 * removed, length is capped, personal values already known in the package are replaced by their
 * pseudonyms wherever they appear, and e-mail addresses, phone numbers, national-identifier-like
 * numbers and internal identifiers (UUIDs) are redacted. Counts per category are reported; values
 * never are.
 *
 * <p>Pattern scrubbing is a safety net, not permission to include free text: free text stays
 * excluded unless the policy and the operator both allow it.
 *
 * <p>Directory pass (post-audit): the names, e-mail addresses and identifiers of every person and
 * account the tenant's memory holds, not only those in the package, are redacted too. Names are
 * matched word by word (each part of a name, so "Jordan" alone is caught, and a hyphenated part on
 * its own), case-insensitively when the word in the text starts with a capital letter; identifiers
 * are matched as whole words, case-insensitively. This over-redacts ordinary capitalised words that
 * happen to be a person's name, which is the safe direction. It cannot catch a name the tenant's
 * memory does not hold (a contractor typed into a title); that residual risk is documented in
 * AI_SECURITY_MODEL.md and is why free text stays marked untrusted.
 */
public final class TextScrubber {

  public static final int MAX_UNTRUSTED_CHARS = 500;

  private static final Pattern CONTROL = Pattern.compile("[\\p{Cc}\\p{Cf}&&[^\\n\\t]]");
  private static final Pattern EMAIL =
      Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");
  private static final Pattern UUID_PATTERN =
      Pattern.compile(
          "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
  // US SSN, UK National Insurance number, and long digit runs (national or tax identifiers).
  private static final Pattern NATIONAL_ID =
      Pattern.compile(
          "\\b\\d{3}-\\d{2}-\\d{4}\\b|\\b[A-CEGHJ-PR-TW-Z]{2}\\s?\\d{2}\\s?\\d{2}\\s?\\d{2}\\s?[A-D]\\b|\\b\\d{9,12}\\b");
  // Grouped phone numbers ("+44 20 7946 0958", "555-123-4567", "(020) 7946 0958"); ISO dates do not
  // match.
  private static final Pattern PHONE =
      Pattern.compile(
          "(?<![\\w])(?:\\+\\d{1,3}[ .-]?)?(?:\\(\\d{2,4}\\)|\\d{2,4})[ .-]\\d{3,4}[ .-]\\d{3,4}(?![\\w])");

  /** Known personal values of this package and their pseudonyms (longest first when applied). */
  private final Map<String, String> known = new LinkedHashMap<>();

  private final Map<String, Integer> counts = new LinkedHashMap<>();

  /** Lower-cased parts of personal names of the tenant's directory (at least two letters). */
  private final java.util.Set<String> nameParts = new java.util.HashSet<>();

  /** Lower-cased identifiers of the tenant's directory (at least four characters). */
  private final java.util.Set<String> identifiers = new java.util.HashSet<>();

  private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{N}][\\p{L}\\p{N}._'\u2019-]*");
  private static final Pattern NAME_SPLIT = Pattern.compile("[\\s\\-'\u2019.,]+");
  private static final Pattern PART_SPLIT = Pattern.compile("[._'\u2019-]+");

  /** A personal name held anywhere in the tenant's memory: each part is redacted wherever found. */
  public void knowDirectoryName(String name) {
    if (name == null) {
      return;
    }
    for (String part : NAME_SPLIT.split(name.trim())) {
      if (part.length() >= 2 && part.codePoints().anyMatch(Character::isLetter)) {
        nameParts.add(part.toLowerCase(Locale.ROOT));
      }
    }
  }

  /** An identifier (account name, employee number) held in the tenant's memory. */
  public void knowDirectoryIdentifier(String id) {
    if (id != null && id.trim().length() >= 4) {
      identifiers.add(id.trim().toLowerCase(Locale.ROOT));
    }
  }

  private String directory(String text) {
    if (nameParts.isEmpty() && identifiers.isEmpty()) {
      return text;
    }
    Matcher m = WORD.matcher(text);
    StringBuilder sb = new StringBuilder();
    int names = 0;
    int ids = 0;
    while (m.find()) {
      String word = m.group();
      String trimmed = word.replaceAll("[._'\u2019-]+$", "");
      String lower = trimmed.toLowerCase(Locale.ROOT);
      String replacement = null;
      if (identifiers.contains(lower)) {
        replacement = "[REDACTED:IDENTIFIER]";
        ids++;
      } else if (Character.isUpperCase(trimmed.codePointAt(0))) {
        if (lower.endsWith("'s") || lower.endsWith("\u2019s")) {
          lower = lower.substring(0, lower.length() - 2);
        }
        boolean hit = nameParts.contains(lower);
        if (!hit) {
          for (String part : PART_SPLIT.split(lower)) {
            if (nameParts.contains(part)) {
              hit = true;
              break;
            }
          }
        }
        if (hit) {
          replacement = "[REDACTED:PERSON_NAME]";
          names++;
        }
      }
      m.appendReplacement(
          sb,
          Matcher.quoteReplacement(
              replacement != null ? replacement + word.substring(trimmed.length()) : word));
    }
    m.appendTail(sb);
    if (names > 0) {
      count("DIRECTORY_PERSON_NAME", names);
    }
    if (ids > 0) {
      count("DIRECTORY_IDENTIFIER", ids);
    }
    return sb.toString();
  }

  public void know(String value, String token) {
    if (value != null && value.trim().length() >= 3) {
      known.put(value.trim(), token);
    }
  }

  public Map<String, Integer> counts() {
    return java.util.Collections.unmodifiableMap(counts);
  }

  /** Whether {@link #scrub} would change the text; counts nothing. */
  public boolean wouldChange(String text) {
    if (text == null) {
      return false;
    }
    Map<String, Integer> saved = new LinkedHashMap<>(counts);
    String out = scrub(text);
    counts.clear();
    counts.putAll(saved);
    return !out.equals(text);
  }

  public String scrub(String text) {
    if (text == null) {
      return null;
    }
    String out = CONTROL.matcher(text).replaceAll("");
    List<Map.Entry<String, String>> ordered =
        known.entrySet().stream()
            .sorted(
                Comparator.comparingInt((Map.Entry<String, String> e) -> e.getKey().length())
                    .reversed())
            .toList();
    for (Map.Entry<String, String> e : ordered) {
      Pattern p = Pattern.compile(Pattern.quote(e.getKey()), Pattern.CASE_INSENSITIVE);
      Matcher m = p.matcher(out);
      int n = 0;
      StringBuilder sb = new StringBuilder();
      while (m.find()) {
        n++;
        m.appendReplacement(sb, Matcher.quoteReplacement(e.getValue()));
      }
      m.appendTail(sb);
      if (n > 0) {
        count("KNOWN_PERSONAL_VALUE", n);
        out = sb.toString();
      }
    }
    out = replace(out, EMAIL, "[REDACTED:EMAIL]", "EMAIL");
    out = directory(out);
    out = replace(out, UUID_PATTERN, "[REDACTED:IDENTIFIER]", "INTERNAL_IDENTIFIER");
    out = replace(out, NATIONAL_ID, "[REDACTED:NATIONAL_ID]", "NATIONAL_ID");
    out = replace(out, PHONE, "[REDACTED:PHONE]", "PHONE");
    if (out.length() > MAX_UNTRUSTED_CHARS) {
      out = out.substring(0, MAX_UNTRUSTED_CHARS);
      count("TRUNCATED_TEXT", 1);
    }
    return out;
  }

  private String replace(String text, Pattern p, String replacement, String category) {
    Matcher m = p.matcher(text);
    int n = 0;
    StringBuilder sb = new StringBuilder();
    while (m.find()) {
      n++;
      m.appendReplacement(sb, Matcher.quoteReplacement(replacement));
    }
    m.appendTail(sb);
    if (n > 0) {
      count(category, n);
    }
    return sb.toString();
  }

  private void count(String category, int n) {
    counts.merge(category, n, Integer::sum);
  }

  /** True if the text contains an internal identifier (used as a final check on a model view). */
  public static boolean containsUuid(String text) {
    return text != null && UUID_PATTERN.matcher(text).find();
  }

  public static String normalise(String s) {
    return s == null ? null : s.trim().toLowerCase(Locale.ROOT);
  }
}
