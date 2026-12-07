package com.continuum.assurance.domain;

import java.util.ArrayList;
import java.util.List;

/** A small RFC 4180 reader (quotes, embedded commas and line breaks, CRLF or LF, optional BOM). */
public final class Csv {

  public record Row(int number, List<String> fields) {}

  public static final class CsvException extends RuntimeException {
    CsvException(String message) {
      super(message);
    }
  }

  private Csv() {}

  /** Rows with their 1-based line numbers; the header is row 1; blank lines are skipped. */
  public static List<Row> parse(String text) {
    String s = text.startsWith("﻿") ? text.substring(1) : text;
    List<Row> rows = new ArrayList<>();
    List<String> fields = new ArrayList<>();
    StringBuilder field = new StringBuilder();
    boolean quoted = false;
    boolean fieldStarted = false;
    int line = 1;
    int rowLine = 1;
    for (int i = 0; i < s.length(); i++) {
      char c = s.charAt(i);
      if (c == 0) {
        throw new CsvException("The file contains a NUL character");
      }
      if (quoted) {
        if (c == '"') {
          if (i + 1 < s.length() && s.charAt(i + 1) == '"') {
            field.append('"');
            i++;
          } else {
            quoted = false;
          }
        } else {
          if (c == '\n') {
            line++;
          }
          field.append(c);
        }
        continue;
      }
      if (c == '"' && !fieldStarted) {
        quoted = true;
        fieldStarted = true;
      } else if (c == '"') {
        throw new CsvException("A quote appears inside an unquoted field on line " + line);
      } else if (c == ',') {
        fields.add(field.toString());
        field.setLength(0);
        fieldStarted = false;
      } else if (c == '\r' || c == '\n') {
        if (c == '\r' && i + 1 < s.length() && s.charAt(i + 1) == '\n') {
          i++;
        }
        fields.add(field.toString());
        field.setLength(0);
        fieldStarted = false;
        if (!(fields.size() == 1 && fields.get(0).isEmpty())) {
          rows.add(new Row(rowLine, fields));
        }
        fields = new ArrayList<>();
        line++;
        rowLine = line;
      } else {
        field.append(c);
        fieldStarted = true;
      }
    }
    if (quoted) {
      throw new CsvException("A quoted field is not closed");
    }
    if (fieldStarted || !field.isEmpty() || !fields.isEmpty()) {
      fields.add(field.toString());
      if (!(fields.size() == 1 && fields.get(0).isEmpty())) {
        rows.add(new Row(rowLine, fields));
      }
    }
    // Number rows by position after the header so row numbers match what a person sees in an
    // editor.
    return rows;
  }
}
