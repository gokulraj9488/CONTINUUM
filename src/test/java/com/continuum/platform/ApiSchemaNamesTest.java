package com.continuum.platform;

import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import io.swagger.v3.oas.annotations.media.Schema;
import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.lang.reflect.WildcardType;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * The published API document names each request and response schema by the class's simple name (or
 * its {@code @Schema(name)}). Two different classes with the same name silently overwrite each
 * other, so one operation is then documented with another's body. This happened once (two {@code
 * LinkFindingRequest} records) and was caught only because the contract test exercised the
 * operation. This test finds every such collision among the types the controllers expose.
 */
class ApiSchemaNamesTest {

  @Test
  void everyExposedSchemaNameBelongsToExactlyOneClass() {
    var classes =
        new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("com.continuum");
    Deque<Class<?>> pending = new ArrayDeque<>();
    for (JavaClass c : classes) {
      if (!c.isAnnotatedWith(RestController.class)) {
        continue;
      }
      for (Method m : c.reflect().getDeclaredMethods()) {
        collect(m.getGenericReturnType(), pending);
        for (Parameter p : m.getParameters()) {
          if (p.isAnnotationPresent(RequestBody.class)) {
            collect(p.getParameterizedType(), pending);
          }
        }
      }
    }
    Map<String, Set<String>> byName = new TreeMap<>();
    Set<Class<?>> seen = new HashSet<>();
    while (!pending.isEmpty()) {
      Class<?> t = pending.pop();
      if (!seen.add(t)) {
        continue;
      }
      Schema schema = t.getAnnotation(Schema.class);
      String name = schema != null && !schema.name().isBlank() ? schema.name() : t.getSimpleName();
      byName.computeIfAbsent(name, k -> new TreeSet<>()).add(t.getName());
      if (t.isRecord()) {
        for (RecordComponent rc : t.getRecordComponents()) {
          collect(rc.getGenericType(), pending);
        }
      }
    }
    Map<String, Set<String>> collisions = new TreeMap<>();
    byName.forEach(
        (name, owners) -> {
          if (owners.size() > 1) {
            collisions.put(name, owners);
          }
        });
    assertThat(seen).as("controller types were found").hasSizeGreaterThan(20);
    assertThat(collisions).as("schema names used by more than one class").isEmpty();
  }

  /** Adds the project's own classes reachable from a type, unwrapping generics and arrays. */
  private static void collect(Type type, Deque<Class<?>> out) {
    if (type instanceof ParameterizedType p) {
      collect(p.getRawType(), out);
      for (Type a : p.getActualTypeArguments()) {
        collect(a, out);
      }
    } else if (type instanceof WildcardType w) {
      for (Type b : w.getUpperBounds()) {
        collect(b, out);
      }
    } else if (type instanceof Class<?> c) {
      if (c.isArray()) {
        collect(c.getComponentType(), out);
      } else if (c.getName().startsWith("com.continuum.") && !c.isEnum()) {
        out.push(c);
      }
    }
  }
}
