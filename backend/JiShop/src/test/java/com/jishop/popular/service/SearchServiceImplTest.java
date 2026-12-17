package com.jishop.popular.service;

import com.jishop.popular.PopularRedisKeys;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;

import java.time.LocalDateTime;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class SearchServiceImplTest {

    @Mock
    private RedisTemplate<String, Object> redisTemplate;
    @Mock
    private ZSetOperations<String, Object> zSetOperations;
    @InjectMocks
    private SearchServiceImpl searchService;

    @BeforeEach
    void setUp() {
        when(redisTemplate.opsForZSet()).thenReturn(zSetOperations);
    }

    @ParameterizedTest(name = "12:{0} 검색 → {1}")
    @CsvSource({
            "0,  popular_keywords:2026121712",
            "30, popular_keywords:2026121712",
            "55, popular_keywords:2026121712",
            "56, popular_keywords_gap:2026121712",
            "59, popular_keywords_gap:2026121712"
    })
    @DisplayName("검색어를 저장한 키에 TTL을 건다 - D2")
    void setsTtlOnSavedKey(int minute, String expectedKey) {
        searchService.saveKeyword("+나이키", LocalDateTime.of(2026, 12, 17, 12, minute));

        verify(zSetOperations).incrementScore(expectedKey, "+나이키", 1.0);
        verify(redisTemplate).expire(expectedKey, PopularRedisKeys.KEYWORD_TTL);
        verify(redisTemplate, never()).expire(eq("2026121712"), any());
        verify(redisTemplate, times(1)).expire(anyString(), any());
    }
}
