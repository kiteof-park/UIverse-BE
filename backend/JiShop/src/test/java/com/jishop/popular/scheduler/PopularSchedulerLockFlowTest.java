package com.jishop.popular.scheduler;

import com.jishop.config.RedisConfig;
import com.jishop.popular.PopularRedisKeys;
import com.jishop.popular.dto.PopularKeywordResponse;
import com.jishop.popular.dto.PopularProductResponse;
import com.jishop.popular.service.PopularCalculationService;
import com.jishop.productscore.dto.ProductScoreResult;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.redisson.Redisson;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.redisson.config.Config;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.RedisTemplate;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.fail;

/**
 * I6(인기 검색어 스케줄러 다중 서버 실행 제어 없음) 동시성 테스트
 * 실제 Redis(localhost:6379)와 Redisson 락으로, 서버 여러 대의 스케줄러가 같은 시각에 돌아도
 * 이전 시간대 gap 병합과 결과 계산이 한 번만 일어나는지 확인한다.
 * 서버 한 대를 스케줄러 객체 하나로 보고, 같은 Redis를 쓰는 객체 두 개를 두 스레드에서 실행한다.
 * 다른 데이터와 섞이지 않도록 2099년 시간대 키만 쓰고, 테스트마다 지운다.
 */
class PopularSchedulerLockFlowTest {

    /** 동시 실행을 여러 번 반복해, 한 번만 우연히 통과하는 경우를 거른다 */
    private static final int ROUNDS = 20;

    /** 기다리는 모든 곳의 제한 시간. 실패할 때 테스트가 멈춰 있지 않게 한다 */
    private static final Duration TIMEOUT = Duration.ofSeconds(5);

    private static final String HOUR = "2099010112";
    private static final String PREVIOUS_HOUR = "2099010111";
    private static final LocalDateTime RUN_AT = LocalDateTime.of(2099, 1, 1, 12, 56, 10);

    private static final String MAIN_KEY = PopularRedisKeys.main(HOUR);
    private static final String PREVIOUS_GAP_KEY = PopularRedisKeys.gap(PREVIOUS_HOUR);
    private static final String RESULT_KEY = PopularRedisKeys.result(HOUR);
    private static final String LOCK_KEY = PopularRedisKeys.lock(HOUR);

    /** 메인 키 10점 + 이전 gap 5점. 한 번만 합치면 15점, 두 번 합치면 20점이다 */
    private static final String KEYWORD = "+나이키";
    private static final double MAIN_SCORE = 10;
    private static final double GAP_SCORE = 5;

    private static LettuceConnectionFactory connectionFactory;
    private static RedisTemplate<String, Object> redisTemplate;
    private static RedissonClient redissonClient;

    private ExecutorService executor;

    @BeforeAll
    static void connect() {
        connectionFactory = new LettuceConnectionFactory(new RedisStandaloneConfiguration("localhost", 6379));
        connectionFactory.afterPropertiesSet();
        connectionFactory.start();
        try (RedisConnection connection = connectionFactory.getConnection()) {
            connection.ping();
        } catch (Exception e) {
            fail("Redis(localhost:6379)에 연결할 수 없다. "
                    + "Docker로 Redis를 띄운 뒤 다시 실행한다: docker run -d -p 6379:6379 redis:7", e);
        }
        // 운영과 같은 직렬화 설정을 쓴다
        redisTemplate = new RedisConfig().redisTemplate(connectionFactory);

        Config config = new Config();
        config.useSingleServer().setAddress("redis://localhost:6379");
        redissonClient = Redisson.create(config);
    }

    @AfterAll
    static void disconnect() {
        if (redissonClient != null) {
            redissonClient.shutdown();
        }
        if (connectionFactory != null) {
            connectionFactory.destroy();
        }
    }

    @BeforeEach
    void setUp() {
        executor = Executors.newFixedThreadPool(2);
        resetKeys();
    }

    @AfterEach
    void tearDown() {
        executor.shutdownNow();
        deleteKeys();
    }

    @Test
    @DisplayName("한 서버가 락을 쥐고 계산하는 동안 다른 서버는 병합·계산 없이 끝난다 - I6, 리뷰 R1-1")
    void secondServerSkipsWhileFirstHoldsLock() throws Exception {
        BlockingCalculation calculation = new BlockingCalculation();
        PopularProductScoreScheduler serverA = new PopularProductScoreScheduler(redisTemplate, calculation, redissonClient);
        PopularProductScoreScheduler serverB = new PopularProductScoreScheduler(redisTemplate, calculation, redissonClient);

        // A가 락을 잡고 병합을 끝낸 뒤, 계산 안에서 멈출 때까지 기다린다
        Future<?> a = executor.submit(() -> serverA.calculateAt(RUN_AT));
        assertThat(calculation.entered.await(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS))
                .as("A가 계산에 들어감").isTrue();
        assertThat(redissonClient.getLock(LOCK_KEY).isLocked()).as("A가 락을 쥐고 있음").isTrue();

        // A가 락을 쥔 채 멈춰 있는 동안 B를 실행한다. 결과는 아직 없다
        Future<?> b = executor.submit(() -> serverB.calculateAt(RUN_AT));
        b.get(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);

        assertThat(redisTemplate.opsForZSet().score(MAIN_KEY, KEYWORD))
                .as("B가 끝난 뒤 점수(A가 한 번만 합침)").isEqualTo(MAIN_SCORE + GAP_SCORE);
        assertThat(calculation.calls).as("B가 끝난 뒤 계산 횟수").hasValue(1);
        assertThat(redisTemplate.hasKey(RESULT_KEY)).as("A가 아직 결과를 저장하지 않음").isFalse();

        // A를 풀어 계산을 끝내게 한다
        calculation.release.countDown();
        a.get(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);

        assertThat(redisTemplate.opsForZSet().score(MAIN_KEY, KEYWORD)).isEqualTo(MAIN_SCORE + GAP_SCORE);
        assertThat(calculation.calls).hasValue(1);
        assertThat(redisTemplate.hasKey(RESULT_KEY)).isTrue();
        assertThat(redissonClient.getLock(LOCK_KEY).isLocked()).isFalse();
    }

    @Test
    @DisplayName("두 서버의 스케줄러가 같은 순간에 출발해도 gap은 한 번만 합치고 계산도 한 번만 한다 - I6")
    void concurrentRunsMergeAndCalculateOnce() throws Exception {
        for (int round = 1; round <= ROUNDS; round++) {
            resetKeys();
            CountingCalculation calculation = new CountingCalculation();
            PopularProductScoreScheduler serverA = new PopularProductScoreScheduler(redisTemplate, calculation, redissonClient);
            PopularProductScoreScheduler serverB = new PopularProductScoreScheduler(redisTemplate, calculation, redissonClient);

            // 두 스케줄러를 같은 순간에 출발시킨다(실제 서버처럼 출발만 맞추고, 겹치는 순서는 정하지 않는다)
            CyclicBarrier start = new CyclicBarrier(2);
            Future<?> a = executor.submit(() -> { start.await(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS); serverA.calculateAt(RUN_AT); return null; });
            Future<?> b = executor.submit(() -> { start.await(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS); serverB.calculateAt(RUN_AT); return null; });
            a.get(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
            b.get(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);

            assertThat(redisTemplate.opsForZSet().score(MAIN_KEY, KEYWORD))
                    .as("%d회차 gap 병합 뒤 점수", round)
                    .isEqualTo(MAIN_SCORE + GAP_SCORE);
            assertThat(calculation.calls).as("%d회차 계산 횟수", round).hasValue(1);
            assertThat(redissonClient.getLock(LOCK_KEY).isLocked()).as("%d회차 락 해제", round).isFalse();
        }
    }

    @Test
    @DisplayName("락을 잡았어도 결과가 이미 있으면 병합·계산을 하지 않는다(늦게 시작한 서버) - I6")
    void skipsWhenResultAlreadyExists() {
        // 다른 서버가 이미 병합·계산을 끝내고 결과를 저장한 상태
        redisTemplate.opsForValue().set(RESULT_KEY, "{\"time\":\"12\",\"keywords\":[]}");
        CountingCalculation calculation = new CountingCalculation();
        PopularProductScoreScheduler lateServer = new PopularProductScoreScheduler(redisTemplate, calculation, redissonClient);

        lateServer.calculateAt(RUN_AT);

        assertThat(redisTemplate.opsForZSet().score(MAIN_KEY, KEYWORD)).isEqualTo(MAIN_SCORE);
        assertThat(redisTemplate.hasKey(PREVIOUS_GAP_KEY)).isTrue();
        assertThat(calculation.calls).hasValue(0);
        assertThat(redissonClient.getLock(LOCK_KEY).isLocked()).isFalse();
    }

    @Test
    @DisplayName("다른 쪽이 락을 쥐고 있으면 기다리지 않고 바로 건너뛴다 - I6")
    void skipsWithoutWaitingWhenLockIsHeld() throws Exception {
        // Redisson 락은 같은 스레드가 다시 잡을 수 있으므로, 다른 스레드에서 쥐고 있는다
        RLock heldByOtherServer = redissonClient.getLock(LOCK_KEY);
        executor.submit(() -> heldByOtherServer.lock()).get();
        CountingCalculation calculation = new CountingCalculation();
        PopularProductScoreScheduler server = new PopularProductScoreScheduler(redisTemplate, calculation, redissonClient);

        try {
            long startedAt = System.nanoTime();
            server.calculateAt(RUN_AT);
            Duration elapsed = Duration.ofNanos(System.nanoTime() - startedAt);

            assertThat(elapsed).isLessThan(Duration.ofSeconds(1));
            assertThat(redisTemplate.opsForZSet().score(MAIN_KEY, KEYWORD)).isEqualTo(MAIN_SCORE);
            assertThat(redisTemplate.hasKey(PREVIOUS_GAP_KEY)).isTrue();
            assertThat(calculation.calls).hasValue(0);
        } finally {
            // 쥐고 있던 스레드와 관계없이 강제로 푼다
            heldByOtherServer.forceUnlock();
        }
    }

    @Test
    @DisplayName("계산이 실패해도 락은 풀리고, 병합한 데이터는 남는다 - I6")
    void releasesLockWhenCalculationFails() {
        PopularCalculationService failing = new CountingCalculation() {
            @Override
            public PopularKeywordResponse calculateAndCacheResult(String key) {
                calls.incrementAndGet();
                throw new IllegalStateException("계산 실패");
            }
        };
        PopularProductScoreScheduler server = new PopularProductScoreScheduler(redisTemplate, failing, redissonClient);

        assertThatThrownBy(() -> server.calculateAt(RUN_AT)).isInstanceOf(IllegalStateException.class);

        assertThat(redissonClient.getLock(LOCK_KEY).isLocked()).isFalse();
        assertThat(redisTemplate.opsForZSet().score(MAIN_KEY, KEYWORD)).isEqualTo(MAIN_SCORE + GAP_SCORE);
        assertThat(redisTemplate.hasKey(RESULT_KEY)).isFalse();
    }

    private void resetKeys() {
        deleteKeys();
        redisTemplate.opsForZSet().add(MAIN_KEY, KEYWORD, MAIN_SCORE);
        redisTemplate.opsForZSet().add(PREVIOUS_GAP_KEY, KEYWORD, GAP_SCORE);
    }

    private static void deleteKeys() {
        redisTemplate.delete(List.of(MAIN_KEY, PREVIOUS_GAP_KEY, RESULT_KEY, LOCK_KEY));
    }

    /**
     * 계산 횟수를 세고, 실제 계산처럼 시간을 조금 쓴 뒤 결과 캐시를 저장하는 가짜 계산 서비스
     * 상품 조회·점수 계산은 이 테스트의 관심사가 아니다.
     */
    private static class CountingCalculation implements PopularCalculationService {

        final AtomicInteger calls = new AtomicInteger();

        @Override
        public PopularKeywordResponse calculateAndCacheResult(String key) {
            calls.incrementAndGet();
            try {
                Thread.sleep(100);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return saveResult(key);
        }

        PopularKeywordResponse saveResult(String key) {
            redisTemplate.opsForValue().set(PopularRedisKeys.result(key), "{\"time\":\"12\",\"keywords\":[]}");
            return new PopularKeywordResponse("12", List.of());
        }

        @Override
        public List<PopularProductResponse> findPopularProductsByKeyword(String keyword, int limit) {
            throw new UnsupportedOperationException();
        }

        @Override
        public PopularProductResponse convertToPopularProductResponse(ProductScoreResult productScore) {
            throw new UnsupportedOperationException();
        }
    }

    /**
     * 계산에 들어오면 신호를 보내고, 풀어 줄 때까지 멈추는 가짜 계산 서비스
     * 락을 쥔 서버가 계산 중인 순간을 테스트가 확정해서 만들 때 쓴다.
     */
    private static class BlockingCalculation extends CountingCalculation {

        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);

        @Override
        public PopularKeywordResponse calculateAndCacheResult(String key) {
            // 들어오는 순간에 센다. 멈춰 있는 동안 다른 서버가 들어오면 2가 된다
            calls.incrementAndGet();
            entered.countDown();
            try {
                if (!release.await(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS)) {
                    throw new IllegalStateException("테스트가 계산을 풀어 주지 않았다");
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
            return saveResult(key);
        }
    }
}
