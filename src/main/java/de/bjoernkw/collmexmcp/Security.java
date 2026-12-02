package de.bjoernkw.collmexmcp;

import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.*;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.bind.annotation.*;

@Configuration
class Security {
  private static final String METADATA = "/.well-known/oauth-protected-resource";
  private final String issuer;
  private final String resource;
  private final String subject;

  Security(
      @Value("${OAUTH_ISSUER}") String issuer,
      @Value("${MCP_RESOURCE}") String resource,
      @Value("${OAUTH_SUBJECT}") String subject) {
    if (subject.isBlank() || !resource.endsWith("/mcp"))
      throw new IllegalArgumentException("Invalid OAuth configuration");
    this.issuer = issuer;
    this.resource = resource;
    this.subject = subject;
  }

  @Bean
  SecurityFilterChain filter(HttpSecurity http) throws Exception {
    var entry =
        (org.springframework.security.web.AuthenticationEntryPoint)
            (req, res, ex) -> {
              res.setHeader(
                  "WWW-Authenticate",
                  "Bearer resource_metadata=\""
                      + resource.substring(0, resource.length() - 4)
                      + METADATA
                      + "/mcp\"");
              res.setStatus(401);
            };
    return http.csrf(csrf -> csrf.disable())
        .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .authorizeHttpRequests(
            a ->
                a.requestMatchers(METADATA, METADATA + "/mcp")
                    .permitAll()
                    .requestMatchers("/mcp")
                    .access(
                        (auth, ctx) ->
                            new AuthorizationDecision(
                                auth.get() instanceof JwtAuthenticationToken jwt
                                    && subject.equals(jwt.getToken().getSubject())
                                    && jwt.getAuthorities().stream()
                                        .anyMatch(x -> x.getAuthority().equals("SCOPE_collmex"))))
                    .anyRequest()
                    .denyAll())
        .oauth2ResourceServer(
            o ->
                o.jwt(j -> {})
                    .authenticationEntryPoint(entry)
                    .protectedResourceMetadata(
                        m ->
                            m.protectedResourceMetadataCustomizer(
                                b ->
                                    b.resource(resource)
                                        .authorizationServer(issuer)
                                        .scope("collmex")
                                        .tlsClientCertificateBoundAccessTokens(false))))
        .exceptionHandling(e -> e.authenticationEntryPoint(entry))
        .build();
  }
}
