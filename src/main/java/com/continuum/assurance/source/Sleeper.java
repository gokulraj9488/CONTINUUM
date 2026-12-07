package com.continuum.assurance.source;

/** Waiting between retries; replaced in tests so they do not sleep. */
@FunctionalInterface
public interface Sleeper {
  void sleep(long millis) throws InterruptedException;
}
