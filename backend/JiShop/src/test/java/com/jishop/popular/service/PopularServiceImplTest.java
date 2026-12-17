package com.jishop.popular.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jishop.popular.PopularRedisKeys;
import com.jishop.popular.dto.PopularKeywordResponse;
import com.jishop.popular.dto.PopularResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * D4(캐시 미스 시 락 없음) 단위 테스트
 * 캐시 미스 경로에서 락을 잡은 요청만 계산하고, 못 잡은 요청은 계산하지 않는지 확인한다.
 */
@ExtendWith(MockitoExtension.class)
class PopularServiceImplTest {

    @Mock
    private RedisTemplate<String, Object> redisTemplate;
    @Mock
    private ValueOperations<String, Object> valueOperations;
    @Mock
    private PopularCalculationService calculationService;
    @Mock
    private RedissonClient redissonClient;
    @Mock
    private RLock lock;

    /** 정각을 걸쳐 시간대가 바뀌지 않도록 조회 시각을 고정한다 */
    private static final LocalDateTime NOW = LocalDateTime.of(2099, 1, 1, 12, 30);

    private final ObjectMapper objectMapper = new ObjectMapper();
    private PopularServiceImpl popularService;

    private String hour;
    private String resultKey;
    private PopularKeywordResponse calculated;
    private String calculatedJson;

    @BeforeEach
    void setUp() throws Exception {
        popularService = new PopularServiceImpl(redisTemplate, objectMapper, calculationService, redissonClient);
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);

        // 조회는 직전 시간대 결과를 읽는다
        hour = PopularRedisKeys.hour(NOW.minusHours(1));
        resultKey = PopularRedisKeys.result(hour);

        calculated = new PopularKeywordResponse(hour.substring(8), List.of(
                new PopularResponse("1", "나이키", List.of())));
        calculatedJson = objectMapper.writeValueAsString(calculated);
    }

    private void givenLock(boolean acquired) throws InterruptedException {
        when(redissonClient.getLock(PopularRedisKeys.lock(hour))).thenReturn(lock);
        when(lock.tryLock(anyLong(), eq(TimeUnit.MILLISECONDS))).thenReturn(acquired);
    }

    @Test
    @DisplayName("캐시 히트면 락을 잡지 않고 캐시를 반환한다")
    void cacheHitSkipsLock() {
        when(valueOperations.get(resultKey)).thenReturn(calculatedJson);

        PopularKeywordResponse response = popularService.getPopularKeywordsAndProducts(10, NOW);

        assertThat(response).isEqualTo(calculated);
        verifyNoInteractions(redissonClient, calculationService);
    }

    @Test
    @DisplayName("캐시 미스에 락을 잡으면 한 번 계산하고 락을 푼다 - D4")
    void cacheMissCalculatesOnceUnderLock() throws Exception {
        when(valueOperations.get(resultKey)).thenReturn(null);
        givenLock(true);
        when(calculationService.calculateAndCacheResult(hour)).thenReturn(calculated);

        PopularKeywordResponse response = popularService.getPopularKeywordsAndProducts(10, NOW);

        assertThat(response).isEqualTo(calculated);
        verify(calculationService, times(1)).calculateAndCacheResult(hour);
        verify(lock).unlock();
    }

    @Test
    @DisplayName("락을 잡은 뒤 캐시가 생겼으면 계산하지 않는다 - D4 재확인")
    void recheckAfterLockSkipsCalculation() throws Exception {
        // 처음 읽을 때는 없고, 락을 기다리는 동안 앞선 요청이 저장했다
        when(valueOperations.get(resultKey)).thenReturn(null, calculatedJson);
        givenLock(true);

        PopularKeywordResponse response = popularService.getPopularKeywordsAndProducts(10, NOW);

        assertThat(response).isEqualTo(calculated);
        verify(calculationService, never()).calculateAndCacheResult(anyString());
        verify(lock).unlock();
    }

    @Test
    @DisplayName("락 대기 시간을 넘기고 캐시도 없으면 계산하지 않고 빈 결과를 반환한다 - D4")
    void lockTimeoutReturnsEmpty() throws Exception {
        when(valueOperations.get(resultKey)).thenReturn(null);
        givenLock(false);

        PopularKeywordResponse response = popularService.getPopularKeywordsAndProducts(10, NOW);

        assertThat(response.time()).isEqualTo(hour.substring(8));
        assertThat(response.keywords()).isEmpty();
        verify(calculationService, never()).calculateAndCacheResult(anyString());
        verify(lock, never()).unlock();
    }

    @Test
    @DisplayName("락 대기 시간을 넘겼어도 그사이 캐시가 생겼으면 캐시를 반환한다")
    void lockTimeoutReturnsCacheIfPresent() throws Exception {
        when(valueOperations.get(resultKey)).thenReturn(null, calculatedJson);
        givenLock(false);

        PopularKeywordResponse response = popularService.getPopularKeywordsAndProducts(10, NOW);

        assertThat(response).isEqualTo(calculated);
        verify(calculationService, never()).calculateAndCacheResult(anyString());
    }

    @Test
    @DisplayName("락 대기 중 인터럽트되면 Redis를 다시 읽지 않고, 인터럽트 상태를 남긴 채 빈 결과를 반환한다 - 리뷰 R1-1")
    void interruptedWhileWaitingReturnsEmpty() throws Exception {
        when(valueOperations.get(resultKey)).thenReturn(null);
        when(redissonClient.getLock(PopularRedisKeys.lock(hour))).thenReturn(lock);
        when(lock.tryLock(anyLong(), eq(TimeUnit.MILLISECONDS))).thenThrow(new InterruptedException());

        try {
            PopularKeywordResponse response = popularService.getPopularKeywordsAndProducts(10, NOW);

            assertThat(response.keywords()).isEmpty();
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
            verify(calculationService, never()).calculateAndCacheResult(anyString());
            // 인터럽트 상태에서는 Redis를 다시 읽지 않는다 (처음 캐시 조회 1번만)
            verify(valueOperations, times(1)).get(resultKey);
        } finally {
            // 다음 테스트에 인터럽트 상태가 남지 않게 지운다
            Thread.interrupted();
        }
    }

    @Test
    @DisplayName("계산이 실패해도 락을 푼다")
    void calculationFailureReleasesLock() throws Exception {
        when(valueOperations.get(resultKey)).thenReturn(null);
        givenLock(true);
        when(calculationService.calculateAndCacheResult(hour)).thenThrow(new IllegalStateException("DB 오류"));

        assertThatThrownBy(() -> popularService.getPopularKeywordsAndProducts(10, NOW))
                .isInstanceOf(IllegalStateException.class);
        verify(lock).unlock();
    }

    @Test
    @DisplayName("상위 5개 조회는 전체 결과에서 5개만 자른다")
    void top5LimitsKeywords() throws Exception {
        List<PopularResponse> ten = java.util.stream.IntStream.rangeClosed(1, 10)
                .mapToObj(i -> new PopularResponse(String.valueOf(i), "검색어" + i, List.of()))
                .toList();
        // 공개 메서드는 현재 시각을 쓰므로, 시간대와 관계없이 어떤 결과 키든 같은 값을 돌려준다
        when(valueOperations.get(anyString()))
                .thenReturn(objectMapper.writeValueAsString(new PopularKeywordResponse(hour.substring(8), ten)));

        PopularKeywordResponse response = popularService.getTop5PopularKeywordsAndProducts();

        assertThat(response.keywords()).hasSize(5);
    }
}
