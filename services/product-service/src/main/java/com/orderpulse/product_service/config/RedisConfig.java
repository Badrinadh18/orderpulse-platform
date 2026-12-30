package com.orderpulse.product_service.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cache.Cache;
import org.springframework.cache.annotation.CachingConfigurer;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.cache.interceptor.CacheErrorHandler;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.cache.RedisCacheConfiguration;
import org.springframework.data.redis.cache.RedisCacheManager;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.serializer.RedisSerializationContext;
import org.springframework.data.redis.serializer.RedisSerializer;
import org.springframework.data.redis.serializer.SerializationException;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;

/**
 * Redis caching configuration for {@code product-service} (Spring Data Redis 4.x / Jackson 3).
 *
 * <p>Uses {@link RedisSerializer#json()} (Jackson 3 under Spring Data Redis 4.0+) instead of
 * deprecated Jackson 2 serializers, honors {@code spring.cache.redis.*} settings from
 * {@code config-repo/product-service.yml}, defers cache writes/evictions until PostgreSQL
 * transactions commit, exposes hit/miss stats to Prometheus, and degrades gracefully to
 * PostgreSQL if Redis is momentarily unavailable.
 *
 * <p>Note: JWT logout blacklist checks ({@code orderpulse:blacklist:}) use Spring Boot's
 * auto-configured {@code StringRedisTemplate} directly inside {@code JwtAuthenticationFilter},
 * keeping auth revocation outside {@code @Cacheable}.
 */
@Slf4j
@Configuration
@EnableCaching
public class RedisConfig implements CachingConfigurer {

    // Shared cache names referenced by @Cacheable / @CacheEvict in services (prevents typos)
    public static final String CACHE_CATEGORIES = "categories";
    public static final String CACHE_CATEGORY_BY_SLUG = "category-by-slug";
    public static final String CACHE_PRODUCT_BY_ID = "product-by-id";
    public static final String CACHE_PRODUCT_BY_SKU = "product-by-sku";

    // Categories change infrequently, so they safely live longer than mutable product/stock entries
    private static final Duration CATEGORY_CACHE_TTL = Duration.ofMinutes(30);

    // Explicitly read from config-repo/product-service.yml because a custom RedisCacheManager
    // bean bypasses Spring Boot's automatic spring.cache.redis.* auto-configuration
    @Value("${spring.cache.redis.time-to-live:600000}")
    private Duration defaultTtl;

    @Value("${spring.cache.redis.cache-null-values:false}")
    private boolean cacheNullValues;

    @Value("${spring.cache.redis.use-key-prefix:true}")
    private boolean useKeyPrefix;

    @Value("${spring.cache.redis.key-prefix:orderpulse:product:}")
    private String keyPrefix;

    /**
     * Builds the primary {@link RedisCacheManager} backed by the authenticated Lettuce
     * {@link RedisConnectionFactory} configured via {@code spring.data.redis.*}.
     */
    @Bean
    public RedisCacheManager cacheManager(RedisConnectionFactory connectionFactory) {
        RedisCacheConfiguration defaultConfig = buildBaseConfig(defaultTtl);
        RedisCacheConfiguration categoryConfig = defaultConfig.entryTtl(CATEGORY_CACHE_TTL);

        // Per-cache TTL overrides (product entries inherit the 10-minute default from Config Server)
        Map<String, RedisCacheConfiguration> cacheConfigs = new HashMap<>();
        cacheConfigs.put(CACHE_CATEGORIES, categoryConfig);
        cacheConfigs.put(CACHE_CATEGORY_BY_SLUG, categoryConfig);
        cacheConfigs.put(CACHE_PRODUCT_BY_ID, defaultConfig);
        cacheConfigs.put(CACHE_PRODUCT_BY_SKU, defaultConfig);

        return RedisCacheManager.builder(connectionFactory)
                .cacheDefaults(defaultConfig)
                .withInitialCacheConfigurations(cacheConfigs)
                // Defers @CachePut / @CacheEvict until PostgreSQL commits (no phantom cache writes)
                .transactionAware()
                // Enables local cache hit/miss counters scraped by Actuator -> Prometheus/Grafana
                .enableStatistics()
                .build();
    }

    /**
     * Graceful degradation: if Redis blips, cache GET/PUT failures fall back to PostgreSQL
     * instead of turning storefront reads into HTTP 500s. Eviction failures log ERROR because
     * stale entries may persist until TTL expiry.
     */
    @Override
    public CacheErrorHandler errorHandler() {
        return new CacheErrorHandler() {
            @Override
            public void handleCacheGetError(RuntimeException ex, Cache cache, Object key) {
                log.warn("Redis GET failed [cache={}, key={}]; falling back to DB: {}",
                        cache.getName(), key, ex.getMessage());
                if (ex instanceof SerializationException) {
                    try {
                        cache.evict(key);
                    } catch (RuntimeException evictEx) {
                        log.debug("Failed to evict unreadable cache entry [cache={}, key={}]: {}",
                                cache.getName(), key, evictEx.getMessage());
                    }
                }
            }

            @Override
            public void handleCachePutError(RuntimeException ex, Cache cache, Object key, Object value) {
                log.warn("Redis PUT failed [cache={}, key={}]: {}",
                        cache.getName(), key, ex.getMessage());
            }

            @Override
            public void handleCacheEvictError(RuntimeException ex, Cache cache, Object key) {
                log.error("Redis EVICT failed [cache={}, key={}]; entry may stay stale until TTL: {}",
                        cache.getName(), key, ex.getMessage());
            }

            @Override
            public void handleCacheClearError(RuntimeException ex, Cache cache) {
                log.error("Redis CLEAR failed [cache={}]; entries may stay stale until TTL: {}",
                        cache.getName(), ex.getMessage());
            }
        };
    }

    // Applies string keys, Jackson 3 JSON values, prefix isolation, and null-value policy
    private RedisCacheConfiguration buildBaseConfig(Duration ttl) {
        RedisCacheConfiguration config = RedisCacheConfiguration.defaultCacheConfig()
                .entryTtl(ttl)
                .serializeKeysWith(
                        RedisSerializationContext.SerializationPair.fromSerializer(RedisSerializer.string())
                )
                .serializeValuesWith(
                        RedisSerializationContext.SerializationPair.fromSerializer(RedisSerializer.json())
                );

        if (!cacheNullValues) {
            config = config.disableCachingNullValues();
        }

        if (useKeyPrefix && !keyPrefix.isBlank()) {
            // Produces keys like orderpulse:product:product-by-id::<uuid>
            config = config.prefixCacheNameWith(keyPrefix);
        } else if (!useKeyPrefix) {
            config = config.disableKeyPrefix();
        }

        return config;
    }
}