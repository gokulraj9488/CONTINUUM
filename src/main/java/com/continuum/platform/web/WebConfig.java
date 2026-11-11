package com.continuum.platform.web;

import java.util.List;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class WebConfig implements WebMvcConfigurer {

  private final CommandContextArgumentResolver commandContextResolver;

  public WebConfig(CommandContextArgumentResolver commandContextResolver) {
    this.commandContextResolver = commandContextResolver;
  }

  @Override
  public void addArgumentResolvers(List<HandlerMethodArgumentResolver> resolvers) {
    resolvers.add(commandContextResolver);
  }
}
