package com.jishop.popular.scheduler;

import com.jishop.popular.PopularRedisKeys;
import com.jishop.popular.service.PopularCalculationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.support.CronExpression;

import java.time.LocalDateTime;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class PopularProductScoreSchedulerTest {

    private static final LocalDateTime RUN_AT = LocalDateTime.of(2026, 12, 17, 12, 56);
    private static final String MAIN_12 = "popular_keywords:2026121712";
    private static final String GAP_11 = "popular_keywords_gap:2026121711";
    private static final String RESULT_12 = "popular_result:2026121712";
    private static final String LOCK_12 = "popular_lock:2026121712";

    @Mock
    private RedisTemplate<String, Object> redisTemplate;
    @Mock
    private ZSetOperations<String, Object> zSetOperations;
    @Mock
    private PopularCalculationService popularCalculationService;
    @Mock
    private RedissonClient redissonClient;
    @Mock
    private RLock lock;
    @InjectMocks
    private PopularProductScoreScheduler scheduler;

    @BeforeEach
    void setUp() throws InterruptedException {
        lenient().when(redisTemplate.opsForZSet()).thenReturn(zSetOperations);
        // 기본은 이 서버가 락을 잡았고 결과가 아직 없는 경우다(서버 한 대일 때의 흐름)
        lenient().when(redissonClient.getLock(LOCK_12)).thenReturn(lock);
        lenient().when(lock.tryLock(0, TimeUnit.MILLISECONDS)).thenReturn(true);
        lenient().when(redisTemplate.hasKey(RESULT_12)).thenReturn(false);
    }

    @Test
    @DisplayName("스케줄러는 56분 10초에 마감해 55분대 저장이 도착할 여유를 둔다 - R1-1")
    void closesAtFiftySixMinutesTenSeconds() throws NoSuchMethodException {
        Scheduled scheduled = PopularProductScoreScheduler.class
                .getMethod("calculatePopularProductScore")
                .getAnnotation(Scheduled.class);
        CronExpression cron = CronExpression.parse(scheduled.cron());

        assertThat(cron.next(LocalDateTime.of(2026, 12, 17, 12, 55, 59)))
                .isEqualTo(LocalDateTime.of(2026, 12, 17, 12, 56, 10));
        assertThat(cron.next(LocalDateTime.of(2026, 12, 17, 12, 56, 10)))
                .isEqualTo(LocalDateTime.of(2026, 12, 17, 13, 56, 10));
    }

    @Test
    @DisplayName("계산 서비스에는 접두어 없는 시간 문자열만 넘긴다 - D1")
    void passesHourWithoutPrefix() {
        when(zSetOperations.size(GAP_11)).thenReturn(0L);

        scheduler.calculateAt(RUN_AT);

        verify(popularCalculationService).calculateAndCacheResult("2026121712");
        verify(popularCalculationService, never()).calculateAndCacheResult(MAIN_12);
    }

    @Test
    @DisplayName("이전 시간대 gap을 계산보다 먼저 병합하고, 병합한 메인 키에 TTL을 다시 건다 - D3, D2")
    void mergesGapBeforeCalculation() {
        when(zSetOperations.size(GAP_11)).thenReturn(3L);

        scheduler.calculateAt(RUN_AT);

        InOrder inOrder = inOrder(zSetOperations, redisTemplate, popularCalculationService);
        inOrder.verify(zSetOperations).unionAndStore(MAIN_12, GAP_11, MAIN_12);
        inOrder.verify(redisTemplate).expire(MAIN_12, PopularRedisKeys.KEYWORD_TTL);
        inOrder.verify(redisTemplate).delete(GAP_11);
        inOrder.verify(popularCalculationService).calculateAndCacheResult("2026121712");
    }

    @Test
    @DisplayName("이전 시간대 gap이 비어 있으면 병합 없이 계산만 한다")
    void skipsMergeWhenGapEmpty() {
        when(zSetOperations.size(GAP_11)).thenReturn(0L);

        scheduler.calculateAt(RUN_AT);

        verify(zSetOperations, never()).unionAndStore(anyString(), anyString(), anyString());
        verify(redisTemplate, never()).delete(anyString());
        verify(popularCalculationService).calculateAndCacheResult("2026121712");
    }

    @Test
    @DisplayName("락을 잡는 중 인터럽트되면 병합·계산 없이 끝내고 인터럽트 상태를 되돌려 둔다 - I6")
    void interruptedWhileLockingSkipsWork() throws InterruptedException {
        when(lock.tryLock(0, TimeUnit.MILLISECONDS)).thenThrow(new InterruptedException());

        try {
            scheduler.calculateAt(RUN_AT);

            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            // 다음 테스트에 인터럽트 상태가 남지 않게 지운다
            Thread.interrupted();
        }
        verify(zSetOperations, never()).size(anyString());
        verify(popularCalculationService, never()).calculateAndCacheResult(anyString());
        verify(lock, never()).unlock();
    }
}
