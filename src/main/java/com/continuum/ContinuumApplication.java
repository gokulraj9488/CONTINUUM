package com.continuum;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/** CONTINUUM modular monolith entry point (ADR-001). Modules: platform, memory. */
@SpringBootApplication
@ConfigurationPropertiesScan
public class ContinuumApplication {

  public static void main(String[] args) {
    SpringApplication.run(ContinuumApplication.class, args);
  }
}
