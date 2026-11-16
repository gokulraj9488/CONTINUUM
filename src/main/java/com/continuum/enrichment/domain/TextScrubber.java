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

  public void know(String value, String token) {
    if (value != null && value.trim().length() >= 3) {
      known.put(value.trim(), token);
    }
  }

  public Map<String, Integer> counts() {
    return java.util.Collections.unmodifiableMap(counts);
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
