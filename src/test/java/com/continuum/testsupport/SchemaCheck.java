package com.continuum.testsupport;

import com.networknt.schema.InputFormat;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import java.util.List;

/**
 * Validates a JSON text against a JSON Schema (draft 2020-12) and returns the messages of every
 * error.
 */
public final class SchemaCheck {

  private SchemaCheck() {}

  public static List<String> validate(String schemaText, String documentText) {
    Schema schema =
        SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12).getSchema(schemaText);
    return schema.validate(documentText, InputFormat.JSON).stream()
        .map(e -> e.getMessage())
        .toList();
  }
}
