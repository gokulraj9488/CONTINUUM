package com.continuum.platform.web;

import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.security.ContinuumAuthentication;
import org.slf4j.MDC;
import org.springframework.core.MethodParameter;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;

/**
 * Lets controllers declare a {@link CommandContext} parameter. It is built only from the authenticated
 * principal; a request body or parameter can never supply tenant or actor.
 */
@Component
public class CommandContextArgumentResolver implements HandlerMethodArgumentResolver {

  @Override
  public boolean supportsParameter(MethodParameter parameter) {
    return CommandContext.class.equals(parameter.getParameterType());
  }

  @Override
  public Object resolveArgument(
      MethodParameter parameter,
      ModelAndViewContainer mavContainer,
      NativeWebRequest webRequest,
      WebDataBinderFactory binderFactory) {
    Authentication auth = SecurityContextHolder.getContext().getAuthentication();
    if (!(auth instanceof ContinuumAuthentication c)) {
      throw new AuthenticationCredentialsNotFoundException("No authenticated principal");
    }
    return c.getPrincipal().toContext(MDC.get(CorrelationIdFilter.MDC_KEY));
  }
}
