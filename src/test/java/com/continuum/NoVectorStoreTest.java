package com.continuum;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * ADR-004: no vector store and no embeddings. Similar cases are found by deterministic, structured
 * scoring over the tenant's own findings ({@code SimilarityScorer}). This guards the absence, so a
 * vector database, an embedding column or an embedding library cannot arrive unnoticed. It also
 * guards ADR-003 (no graph database).
 */
class NoVectorStoreTest {

  private static final Pattern VECTOR_LIBRARIES =
      Pattern.compile(
          "pgvector|lucene|elasticsearch|opensearch|pinecone|weaviate|qdrant|milvus|chroma"
              + "|langchain4j|faiss|hnswlib|jvector|embedding",
          Pattern.CASE_INSENSITIVE);

  @Test
  void noMigrationCreatesAVectorExtensionOrColumn() throws IOException {
    try (Stream<Path> files = Files.list(Path.of("src", "main", "resources", "db", "migration"))) {
      List<Path> migrations = files.filter(p -> p.toString().endsWith(".sql")).toList();
      assertThat(migrations).isNotEmpty();
      for (Path m : migrations) {
        String sql = Files.readString(m).toLowerCase(Locale.ROOT);
        assertThat(sql).as(m.toString()).doesNotContain("create extension");
        assertThat(sql).as(m.toString()).doesNotContainPattern("\\bvector\\s*\\(");
        assertThat(sql).as(m.toString()).doesNotContain("embedding");
      }
    }
  }

  @Test
  void theBuildDeclaresNoVectorOrEmbeddingLibrary() throws IOException {
    String pom = Files.readString(Path.of("pom.xml"));
    var artifacts =
        Pattern.compile("<artifactId>([^<]+)</artifactId>")
            .matcher(pom)
            .results()
            .map(r -> r.group(1))
            .toList();
    assertThat(artifacts).isNotEmpty();
    assertThat(artifacts).noneMatch(a -> VECTOR_LIBRARIES.matcher(a).find());
  }

  @Test
  void noProductionClassUsesAVectorOrEmbeddingLibrary() {
    JavaClasses classes =
        new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("com.continuum");
    noClasses()
        .should()
        .dependOnClassesThat()
        .resideInAnyPackage(
            "com.pgvector..",
            "org.apache.lucene..",
            "co.elastic..",
            "org.opensearch..",
            "io.pinecone..",
            "io.weaviate..",
            "io.qdrant..",
            "io.milvus..",
            "dev.langchain4j..")
        .because("ADR-004: similar cases use structured scoring, not a vector store")
        .check(classes);
  }

  /**
   * ADR-003: no graph database either. Relationships are temporal facts in PostgreSQL (see {@code
   * RelationshipSemanticsIT}); a graph store or graph driver arriving in the build or the code
   * fails here.
   */
  @Test
  void noGraphDatabaseIsDeclaredOrUsed() throws IOException {
    Pattern graphLibraries =
        Pattern.compile(
            "neo4j|tinkerpop|gremlin|janusgraph|arangodb|orientdb|dgraph|memgraph|neptune",
            Pattern.CASE_INSENSITIVE);
    String pom = Files.readString(Path.of("pom.xml"));
    assertThat(
            Pattern.compile("<(?:groupId|artifactId)>([^<]+)</(?:groupId|artifactId)>")
                .matcher(pom)
                .results()
                .map(r -> r.group(1))
                .toList())
        .noneMatch(a -> graphLibraries.matcher(a).find());
    JavaClasses classes =
        new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("com.continuum");
    noClasses()
        .should()
        .dependOnClassesThat()
        .resideInAnyPackage(
            "org.neo4j..",
            "org.apache.tinkerpop..",
            "org.janusgraph..",
            "com.arangodb..",
            "com.orientechnologies..",
            "io.dgraph..")
        .because("ADR-003: relationships are temporal facts, not a graph database")
        .check(classes);
  }
}
