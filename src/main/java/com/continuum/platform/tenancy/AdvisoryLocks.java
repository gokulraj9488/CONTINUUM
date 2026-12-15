package com.continuum.platform.tenancy;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.springframework.stereotype.Component;

/**
 * A named, cross-instance lock for background work that must not run twice at once (for example the
 * scheduled Entra synchronisation of one tenant). It holds one dedicated connection and a
 * session-level PostgreSQL advisory lock for the duration of the work, so it works across the
 * several short tenant transactions the work itself opens (which may not be nested in one). The
 * lock holds no tenant data; the key is only a name.
 */
@Component
public class AdvisoryLocks {

  private final DataSource dataSource;

  public AdvisoryLocks(DataSource dataSource) {
    this.dataSource = dataSource;
  }

  /** Runs the work if the lock is free, and returns empty if another holder has it. */
  public <T> Optional<T> tryWith(String key, Supplier<T> work) {
    try (Connection c = dataSource.getConnection()) {
      if (!scalar(c, "SELECT pg_try_advisory_lock(hashtext(?))", key)) {
        return Optional.empty();
      }
      try {
        return Optional.ofNullable(work.get());
      } finally {
        try {
          scalar(c, "SELECT pg_advisory_unlock(hashtext(?))", key);
        } catch (SQLException e) {
          // Never hand a connection that still holds a lock back to the pool.
          try (PreparedStatement ps = c.prepareStatement("SELECT pg_advisory_unlock_all()")) {
            ps.execute();
          } catch (SQLException ignored) {
            c.close();
          }
        }
      }
    } catch (SQLException e) {
      throw new IllegalStateException("The advisory lock could not be used", e);
    }
  }

  private static boolean scalar(Connection c, String sql, String key) throws SQLException {
    try (PreparedStatement ps = c.prepareStatement(sql)) {
      ps.setString(1, key);
      try (ResultSet rs = ps.executeQuery()) {
        return rs.next() && rs.getBoolean(1);
      }
    }
  }
}
