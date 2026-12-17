package com.jishop.popular.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jishop.product.repository.ProductRepository;
import com.jishop.productscore.service.ProductScoreService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.ZSetOperations;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.LinkedHashSet;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class PopularCalculationServiceImplTest {

    @Mock
    private RedisTemplate<String, Object> redisTemplate;
    @Mock
    private ZSetOperations<String, Object> zSetOperations;
    @Mock
    private ValueOperations<String, Object> valueOperations;
    @Mock
    private ProductRepository productRepository;
    @Mock
    private ProductScoreService productScoreService;

    private PopularCalculationServiceImpl calculationService;

    @BeforeEach
    void setUp() {
        calculationService = new PopularCalculationServiceImpl(
                redisTemplate, productRepository, productScoreService, new ObjectMapper());
        when(redisTemplate.opsForZSet()).thenReturn(zSetOperations);
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(zSetOperations.reverseRangeWithScores(anyString(), eq(0L), eq(9L)))
                .thenReturn(new LinkedHashSet<>());
    }

    @Test
    @DisplayName("시간 문자열로 메인 키를 읽고 결과 키에 저장한다 - D1")
    void readsMainKeyAndWritesResultKey() {
        calculationService.calculateAndCacheResult("2026121712");

        verify(zSetOperations).reverseRangeWithScores("popular_keywords:2026121712", 0, 9);
        verify(valueOperations).set(eq("popular_result:2026121712"), anyString());
    }

    @Test
    @DisplayName("결과 캐시는 계산 시각이 아니라 제공 시간대 종료 + 10분에 만료된다 - D11")
    void resultExpiresAtFixedTime() {
        calculationService.calculateAndCacheResult("2026121712");

        verify(redisTemplate).expireAt("popular_result:2026121712",
                LocalDateTime.of(2026, 12, 17, 14, 10).atZone(ZoneId.systemDefault()).toInstant());
        verify(redisTemplate, never()).expire(anyString(), any(Duration.class));
    }
}
