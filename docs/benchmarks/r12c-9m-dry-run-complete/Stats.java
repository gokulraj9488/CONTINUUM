import java.sql.*;
public class Stats {
  public static void main(String[] a) throws Exception {
    try (Connection c = DriverManager.getConnection(a[0], "postgres", System.getenv("PGPW")); Statement s = c.createStatement()) {
      ResultSet r = s.executeQuery("select pg_database_size('continuum'), (select count(*) from pg_stat_activity where datname='continuum'), (select count(*) from pg_stat_activity where datname='continuum' and state='active')");
      r.next();
      System.out.println(r.getLong(1) + "|" + r.getLong(2) + "|" + r.getLong(3));
    }
  }
}
