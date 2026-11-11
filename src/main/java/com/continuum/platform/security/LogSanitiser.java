package com.continuum.platform.security;

/**
 * Makes request-derived text safe to put in a log line. Only the path is ever logged, and only
 * after every character outside a conservative set is replaced, so a crafted path cannot forge or
 * split log lines.
 */
final class LogSanitiser {

  private static final int MAX = 200;

  private LogSanitiser() {}

  static String path(String uri) {
    if (uri == null) {
      return "-";
    }
    StringBuilder out = new StringBuilder(Math.min(uri.length(), MAX));
    for (int i = 0; i < uri.length() && i < MAX; i++) {
      char c = uri.charAt(i);
      boolean safe =
          (c >= 'a' && c <= 'z')
              || (c >= 'A' && c <= 'Z')
              || (c >= '0' && c <= '9')
              || c == '/'
              || c == '-'
              || c == '_'
              || c == '.'
              || c == '~'
              || c == '%';
      out.append(safe ? c : '?');
    }
    return out.toString();
  }
}
