package com.orderpulse.common.security.autoconfigure;

import com.orderpulse.common.security.JwtAuthenticationFilter;
import com.orderpulse.common.security.JwtProperties;
import com.orderpulse.common.security.JwtTokenService;
import com.orderpulse.common.security.exception.ProblemDetailAccessDeniedHandler;
import com.orderpulse.common.security.exception.ProblemDetailAuthenticationEntryPoint;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.util.StringUtils;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.util.Objects;

/**
 * Spring Boot 4 auto-configuration for {@code common-security}.
 *
 * <p>Uses {@code afterName} strings pointing to Spring Boot 4's modularized
 * auto-configuration packages so this class loads safely even when optional
 * starters (Redis or WebMVC/Jackson) are absent from a consuming service's
 * classpath:</p>
 * <ul>
 *   <li>{@code DataRedisAutoConfiguration} registers {@link StringRedisTemplate}.</li>
 *   <li>{@code JacksonAutoConfiguration} and {@code WebMvcAutoConfiguration}
 *       register the Jackson 3 {@code JsonMapper} (an {@link ObjectMapper})
 *       with {@code ProblemDetailJacksonMixin} already applied.</li>
 * </ul>
 *
 * <p>Registered via
 * {@code META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports}
 * (File #9) so consuming services need zero {@code @ComponentScan} overrides.</p>
 */
@Slf4j
@AutoConfiguration(afterName = {
        "org.springframework.boot.data.redis.autoconfigure.DataRedisAutoConfiguration",
        "org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration",
        "org.springframework.boot.webmvc.autoconfigure.WebMvcAutoConfiguration"
})
@EnableConfigurationProperties(JwtProperties.class)
public class CommonSecurityAutoConfiguration {

    /**
     * Default Redis namespace matching {@code product-service} and {@code order-service};
     * overridden whenever {@code redis.prefix.token-blacklist} is set in Config Server.
     */
    private static final String DEFAULT_BLACKLIST_PREFIX = "orderpulse:blacklist:";

    // ── Core JWT Service ──────────────────────────────────────────────────────

    /**
     * Registers {@link JwtTokenService} using {@link ObjectProvider} to resolve
     * {@link JwtTokenService.TokenBlacklist} lazily at instantiation time (avoids
     * {@code @ConditionalOnBean} ordering traps across sibling {@code @Bean} methods
     * and falls back cleanly to {@code NOOP} in Redis-less test slices).
     */
    @Bean
    @ConditionalOnMissingBean(JwtTokenService.class)
    public JwtTokenService jwtTokenService(
            JwtProperties jwtProperties,
            ObjectProvider<JwtTokenService.TokenBlacklist> tokenBlacklistProvider) {

        JwtTokenService.TokenBlacklist tokenBlacklist =
                tokenBlacklistProvider.getIfAvailable(() -> JwtTokenService.TokenBlacklist.NOOP);

        if (jwtProperties.blacklistEnabled() && tokenBlacklist == JwtTokenService.TokenBlacklist.NOOP) {
            log.warn("jwt.blacklist-enabled=true but no TokenBlacklist bean is available "
                    + "(StringRedisTemplate missing); JWT logout revocation checks will run as NOOP.");
        }

        return new JwtTokenService(jwtProperties, tokenBlacklist);
    }

    // ── Optional Redis Blacklist Integration ──────────────────────────────────

    /**
     * Isolated behind string-based {@code @ConditionalOnClass} so services without
     * {@code spring-boot-starter-data-redis} never fail class introspection.
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "org.springframework.data.redis.core.StringRedisTemplate")
    static class RedisTokenBlacklistConfiguration {

        @Bean
        @ConditionalOnBean(StringRedisTemplate.class)
        @ConditionalOnMissingBean(JwtTokenService.TokenBlacklist.class)
        public JwtTokenService.TokenBlacklist redisTokenBlacklist(
                StringRedisTemplate redisTemplate,
                @Value("${redis.prefix.token-blacklist:" + DEFAULT_BLACKLIST_PREFIX + "}")
                String blacklistPrefix) {

            log.info("Wired Redis JWT TokenBlacklist [prefix={}]", blacklistPrefix);
            return new RedisTokenBlacklist(redisTemplate, blacklistPrefix);
        }
    }

    // ── Optional Servlet JWT Filter Integration ───────────────────────────────

    /**
     * Registers {@link JwtAuthenticationFilter} for servlet microservices only
     * (skipped in reactive WebFlux services such as {@code api-gateway}).
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    @ConditionalOnClass(name = {
            "jakarta.servlet.http.HttpServletRequest",
            "org.springframework.web.filter.OncePerRequestFilter",
            "org.springframework.boot.web.servlet.FilterRegistrationBean"
    })
    static class ServletJwtFilterConfiguration {

        @Bean
        @ConditionalOnMissingBean(JwtAuthenticationFilter.class)
        public JwtAuthenticationFilter jwtAuthenticationFilter(JwtTokenService jwtTokenService) {
            return new JwtAuthenticationFilter(jwtTokenService);
        }

        /**
         * Disables Spring Boot's automatic servlet-container registration for
         * {@link JwtAuthenticationFilter} so it runs exactly once inside Spring
         * Security's {@code SecurityFilterChain} rather than twice.
         */
        @Bean
        @ConditionalOnMissingBean(
                value = JwtAuthenticationFilter.class,
                parameterizedContainer = FilterRegistrationBean.class
        )
        public FilterRegistrationBean<JwtAuthenticationFilter> jwtAuthenticationFilterRegistration(
                JwtAuthenticationFilter jwtAuthenticationFilter) {
            FilterRegistrationBean<JwtAuthenticationFilter> registration =
                    new FilterRegistrationBean<>(jwtAuthenticationFilter);
            registration.setEnabled(false);
            return registration;
        }
    }

    // ── Optional RFC 9457 Filter-Chain Error Handlers ─────────────────────────

    /**
     * Wires the shared Jackson 3 {@link ObjectMapper} bean into the filter-chain
     * {@code 401} and {@code 403} RFC 9457 handlers. Back-offs check the interface
     * types so any custom {@link AuthenticationEntryPoint} or
     * {@link AccessDeniedHandler} overrides them cleanly without bean ambiguity,
     * while returning concrete types allows injection by either interface or class.
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    @ConditionalOnClass(name = {
            "jakarta.servlet.http.HttpServletRequest",
            "tools.jackson.databind.ObjectMapper"
    })
    static class ProblemDetailHandlersConfiguration {

        @Bean
        @ConditionalOnBean(ObjectMapper.class)
        @ConditionalOnMissingBean(AuthenticationEntryPoint.class)
        public ProblemDetailAuthenticationEntryPoint problemDetailAuthenticationEntryPoint(
                ObjectMapper objectMapper) {
            return new ProblemDetailAuthenticationEntryPoint(objectMapper);
        }

        @Bean
        @ConditionalOnBean(ObjectMapper.class)
        @ConditionalOnMissingBean(AccessDeniedHandler.class)
        public ProblemDetailAccessDeniedHandler problemDetailAccessDeniedHandler(
                ObjectMapper objectMapper) {
            return new ProblemDetailAccessDeniedHandler(objectMapper);
        }
    }

    // ── Redis-Backed TokenBlacklist Implementation ────────────────────────────

    /**
     * Shares the exact Redis keyspace and value format ({@code "true"}) written by
     * {@code user-service}, while using {@code hasKey} on reads to avoid transferring
     * the value payload over the wire.
     */
    private static final class RedisTokenBlacklist implements JwtTokenService.TokenBlacklist {

        private static final String BLACKLISTED_VALUE = "true";

        private final StringRedisTemplate redisTemplate;
        private final String blacklistPrefix;

        private RedisTokenBlacklist(StringRedisTemplate redisTemplate, String blacklistPrefix) {
            this.redisTemplate = Objects.requireNonNull(redisTemplate, "redisTemplate must not be null");
            if (!StringUtils.hasText(blacklistPrefix)) {
                throw new IllegalArgumentException("redis.prefix.token-blacklist must not be blank");
            }
            this.blacklistPrefix = blacklistPrefix;
        }

        @Override
        public boolean isBlacklisted(String jti) {
            if (!StringUtils.hasText(jti)) {
                return false;
            }
            return Boolean.TRUE.equals(redisTemplate.hasKey(blacklistPrefix + jti));
        }

        @Override
        public void blacklist(String jti, Duration ttl) {
            if (!StringUtils.hasText(jti) || ttl == null || ttl.isZero() || ttl.isNegative()) {
                return;
            }
            redisTemplate.opsForValue().set(blacklistPrefix + jti, BLACKLISTED_VALUE, ttl);
        }
    }
}