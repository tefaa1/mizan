package app.mizan.platform.security;

import app.mizan.platform.security.PlatformSecurityProperties.CookieSecure;
import jakarta.servlet.DispatcherType;
import java.time.InstantSource;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationProvider;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.session.NullAuthenticatedSessionStrategy;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfTokenRepository;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * Web security for the API: stateless sessions in a signed cookie, CSRF on every state-changing request, permissions
 * as authorities.
 *
 * <ul>
 *   <li><b>Session.</b> An HS256 JWT ({@link SessionTokens}) in the HttpOnly cookie {@value SessionCookies#NAME}, read by
 *       a cookie {@code BearerTokenResolver} and verified by Spring Security's Nimbus decoder. The only server-side
 *       state is the user's session version, which makes tokens revocable ({@link SessionVersions}).</li>
 *   <li><b>CSRF.</b> Double-submit cookie for the SPA ({@code csrf.spa()}): the cookie {@code XSRF-TOKEN} is readable by
 *       JavaScript and must be echoed in the {@code X-XSRF-TOKEN} header. Only {@code /api/webhooks/**} is exempt (those
 *       endpoints verify an HMAC instead).</li>
 *   <li><b>Tenant.</b> After authentication, {@link TenantSessionFilter} checks that the session is still alive and binds
 *       its tenant for the request.</li>
 *   <li><b>Actuator.</b> Only the health probes are reachable ({@code /actuator/health/**}, public). Every other
 *       actuator path is denied to everyone: permissions are per tenant (every demo visitor is the owner of a sandbox),
 *       so none of them may guard process-wide operational data. Metrics, when needed, belong on a management port that
 *       only the internal network reaches.</li>
 *   <li><b>Errors.</b> 401 and 403 are problem+json with a {@code code} ({@link ProblemAuthenticationEntryPoint},
 *       {@link ProblemAccessDeniedHandler}).</li>
 * </ul>
 *
 * <p>The bearer-token filter is wired by hand instead of through {@code oauth2ResourceServer()}: that DSL exempts every
 * request carrying a bearer token from CSRF protection, which is right for an Authorization header but would switch
 * CSRF off for every cookie-authenticated request here.
 */
@Configuration(proxyBeanMethods = false)
@EnableMethodSecurity
@EnableConfigurationProperties({PlatformSecurityProperties.class, AuthProperties.class})
class SecurityConfiguration {

    /**
     * Endpoints that need no session. The session cookie is not even read there, so a stale cookie cannot break them
     * ({@code /api/meta/ai} alone uses a valid back-office one, see {@link SessionCookieTokenResolver}).
     * Includes the springdoc UI assets, which live next to {@code springdoc.swagger-ui.path}.
     */
    static final List<String> PUBLIC_ENDPOINTS = List.of(
            "/api/meta/**",
            "/api/auth/personas",
            "/api/auth/demo-login",
            "/api/openapi/**",
            "/api/openapi.yaml",
            "/api/docs/**",
            "/api/swagger-ui/**",
            "/api/webhooks/**",
            "/actuator/health/**");

    /** Fallback for {@code app.security.jwt-secret}, read from the environment. */
    static final String SECRET_ENVIRONMENT_VARIABLE = "MIZAN_JWT_SECRET";

    @Bean
    SecurityFilterChain apiSecurityFilterChain(HttpSecurity http, JwtDecoder jwtDecoder, SessionCookies cookies,
            TenantActivityTracker activity, SessionVersions versions, PlatformSecurityProperties properties,
            JsonMapper json) throws Exception {
        SecurityProblemWriter problems = new SecurityProblemWriter(json);
        AuthenticationEntryPoint entryPoint = new ProblemAuthenticationEntryPoint(problems, cookies);
        RequestMatcher publicEndpoints = publicEndpoints();

        http
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(csrf -> csrf
                        .spa()
                        .csrfTokenRepository(csrfTokenRepository(properties.cookieSecure()))
                        // without server sessions every request authenticates anew, and the default strategy would
                        // replace the token each time: a write racing a background GET then failed with 403
                        .sessionAuthenticationStrategy(new NullAuthenticatedSessionStrategy())
                        .ignoringRequestMatchers("/api/webhooks/**"))
                .logout(AbstractHttpConfigurer::disable)
                .requestCache(AbstractHttpConfigurer::disable)
                .exceptionHandling(exceptions -> exceptions
                        .authenticationEntryPoint(entryPoint)
                        .accessDeniedHandler(new ProblemAccessDeniedHandler(problems)))
                .addFilter(sessionCookieAuthentication(jwtDecoder, publicEndpoints, entryPoint))
                .addFilterAfter(new TenantSessionFilter(activity, versions, entryPoint, problems),
                        BearerTokenAuthenticationFilter.class)
                .authorizeHttpRequests(requests -> requests
                        // async (SSE) and error dispatches continue a request that was already authorized
                        .dispatcherTypeMatchers(DispatcherType.ASYNC, DispatcherType.ERROR).permitAll()
                        .requestMatchers(publicEndpoints).permitAll()
                        // r2a P1: LOGIN and ENROL need no session; STEP_UP checks the session itself
                        .requestMatchers(org.springframework.http.HttpMethod.POST, "/api/auth/credentials").permitAll()
                        .requestMatchers("/api/**").authenticated()
                        // the provider mocks of profile "mocks" act in the caller's tenant (session + CSRF)
                        .requestMatchers("/mock/**").authenticated()
                        // health is public (above); nothing else of the actuator is for tenants' users, whatever
                        // their permissions
                        .requestMatchers("/actuator/**").denyAll()
                        .anyRequest().denyAll());
        return http.build();
    }

    @Bean
    SessionSigningKey sessionSigningKey(PlatformSecurityProperties properties, Environment environment) {
        return SessionSigningKey.resolve(properties.jwtSecret(), environment.getProperty(SECRET_ENVIRONMENT_VARIABLE));
    }

    @Bean
    JwtEncoder sessionJwtEncoder(SessionSigningKey key) {
        return NimbusJwtEncoder.withSecretKey(key.secretKey()).algorithm(MacAlgorithm.HS256).build();
    }

    /**
     * Accepts only HS256 tokens signed with our key, from our issuer, for the back office ({@code aud}), unexpired, with
     * every session claim present.
     */
    @Bean
    JwtDecoder sessionJwtDecoder(SessionSigningKey key, PlatformSecurityProperties properties) {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withSecretKey(key.secretKey()).macAlgorithm(MacAlgorithm.HS256).build();
        decoder.setJwtValidator(JwtValidators.createDefaultWithValidators(
                new JwtIssuerValidator(properties.issuer()),
                new JwtClaimValidator<Object>(JwtClaimNames.AUD,
                        aud -> aud instanceof Collection<?> audiences && (audiences.contains(SessionTokens.BACKOFFICE_AUDIENCE)
                                || audiences.contains(SessionTokens.PORTAL_AUDIENCE))),
                requiredClaim(JwtClaimNames.SUB),
                requiredClaim(SessionTokens.TENANT_CLAIM),
                requiredClaim(SessionTokens.PERSONA_CLAIM),
                requiredClaim(SessionTokens.ROLES_CLAIM),
                requiredClaim(SessionTokens.PERMISSIONS_CLAIM),
                requiredClaim(SessionTokens.ENTITIES_CLAIM)));
        return decoder;
    }

    @Bean
    SessionTokens sessionTokens(JwtEncoder sessionJwtEncoder, JwtDecoder sessionJwtDecoder,
            PlatformSecurityProperties properties) {
        return new SessionTokens(sessionJwtEncoder, sessionJwtDecoder, properties.issuer(), properties.sessionTtl(),
                InstantSource.system());
    }

    @Bean
    SessionCookies sessionCookies(PlatformSecurityProperties properties) {
        return new SessionCookies(properties.sessionTtl(), properties.cookieSecure());
    }

    @Bean
    TenantActivityTracker tenantActivityTracker(JdbcClient jdbc, PlatformSecurityProperties properties) {
        return new TenantActivityTracker(jdbc, properties.activityInterval(), InstantSource.system());
    }

    /** Reads in a transaction of its own (bound to the session's tenant), even when called inside another one. */
    @Bean
    SessionVersions sessionVersions(JdbcClient jdbc, PlatformTransactionManager transactionManager,
            PlatformSecurityProperties properties) {
        TransactionTemplate readOnly = new TransactionTemplate(transactionManager);
        readOnly.setReadOnly(true);
        readOnly.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        return new SessionVersions(jdbc, readOnly, properties.sessionCheckInterval());
    }

    static RequestMatcher publicEndpoints() {
        PathPatternRequestMatcher.Builder paths = PathPatternRequestMatcher.withDefaults();
        return new OrRequestMatcher(PUBLIC_ENDPOINTS.stream().<RequestMatcher>map(paths::matcher).toList());
    }

    /**
     * Verifies the cookie's token on every non-public request. Authorities are the {@code perms} claim without prefix
     * (so {@code hasAuthority('audit:read')} works); the principal name is the user id.
     */
    private static BearerTokenAuthenticationFilter sessionCookieAuthentication(JwtDecoder decoder,
            RequestMatcher publicEndpoints, AuthenticationEntryPoint entryPoint) {
        // the authorities are the permissions in effect for the request's entity (SessionUser.of: the eperms entry of the
        // X-Mizan-Entity header, else of the default entity; the perms claim for tokens without eperms; fix SEC-1)
        JwtAuthenticationConverter toAuthentication = new JwtAuthenticationConverter();
        toAuthentication.setJwtGrantedAuthoritiesConverter(jwt -> SessionUser.of(jwt).permissions().stream()
                .<GrantedAuthority>map(SimpleGrantedAuthority::new)
                .toList());

        JwtAuthenticationProvider provider = new JwtAuthenticationProvider(decoder);
        provider.setJwtAuthenticationConverter(toAuthentication);
        BearerTokenAuthenticationConverter tokenFromCookie = new BearerTokenAuthenticationConverter();
        tokenFromCookie.setBearerTokenResolver(new SessionCookieTokenResolver(publicEndpoints,
                token -> isBackOfficeSession(decoder, token)));
        BearerTokenAuthenticationFilter filter = new BearerTokenAuthenticationFilter(new ProviderManager(provider), tokenFromCookie);
        filter.setAuthenticationEntryPoint(entryPoint);
        return filter;
    }

    private static boolean isBackOfficeSession(JwtDecoder decoder, String token) {
        try {
            return decoder.decode(token).getAudience().contains(SessionTokens.BACKOFFICE_AUDIENCE);
        } catch (JwtException e) {
            return false;
        }
    }

    /** {@code XSRF-TOKEN}: readable by scripts (double submit), SameSite=Lax, Secure like the session cookie. */
    private static CsrfTokenRepository csrfTokenRepository(CookieSecure cookieSecure) {
        CookieCsrfTokenRepository repository = CookieCsrfTokenRepository.withHttpOnlyFalse();
        repository.setCookieCustomizer(cookie -> {
            cookie.sameSite("Lax");
            // AUTO keeps the repository's own default, which follows request.isSecure()
            if (cookieSecure != CookieSecure.AUTO) {
                cookie.secure(cookieSecure == CookieSecure.ALWAYS);
            }
        });
        return repository;
    }

    private static OAuth2TokenValidator<Jwt> requiredClaim(String claim) {
        return new JwtClaimValidator<>(claim, Objects::nonNull);
    }
}
