package com.jishop.popular.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jishop.config.RedisConfig;
import com.jishop.popular.PopularRedisKeys;
import com.jishop.popular.dto.PopularKeywordResponse;
import com.jishop.popular.dto.PopularProductResponse;
import com.jishop.popular.dto.PopularResponse;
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
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * D4(캐시 미스 시 락 없음) 동시성 테스트
 * 실제 Redis(localhost:6379)와 Redisson 락으로, 동시에 캐시를 놓친 요청 중 한 요청만 계산하는지 확인한다.
 * 상품 조회·점수 계산은 이 테스트의 관심사가 아니므로, 시간이 걸리는 가짜 계산 서비스를 쓴다.
 */
class PopularCacheLockFlowTest {

    private static final int REQUESTS = 10;

    /** 정각을 걸쳐 시간대가 바뀌지 않고, 실제 시간대 키와 섞이지 않도록 먼 미래 시각으로 고정한다 */
    private static final LocalDateTime NOW = LocalDateTime.of(2099, 1, 1, 12, 30);

    private static LettuceConnectionFactory connectionFactory;
    private static RedisTemplate<String, Object> redisTemplate;
    private static RedissonClient redissonClient;

    private final ObjectMapper objectMapper = new ObjectMapper();

    private String hour;
    private String resultKey;
    private String lockKey;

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
        // 조회는 직전 시간대 결과를 읽으므로 같은 시간대 키를 쓴다
        hour = PopularRedisKeys.hour(NOW.minusHours(1));
        resultKey = PopularRedisKeys.result(hour);
        lockKey = PopularRedisKeys.lock(hour);
        redisTemplate.delete(List.of(resultKey, lockKey));
    }

    @AfterEach
    void tearDown() {
        redisTemplate.delete(List.of(resultKey, lockKey));
    }

    @Test
    @DisplayName("동시에 캐시를 놓친 요청 중 한 요청만 계산하고, 나머지는 그 결과를 읽는다 - D4")
    void concurrentMissesCalculateOnce() throws Exception {
        SlowCalculation calculation = new SlowCalculation(Duration.ofMillis(500));
        PopularServiceImpl service = new PopularServiceImpl(redisTemplate, objectMapper, calculation, redissonClient);

        List<PopularKeywordResponse> responses = requestConcurrently(service);

        assertThat(calculation.calls.get()).isEqualTo(1);
        assertThat(responses).hasSize(REQUESTS).allMatch(r -> r.equals(calculation.result));
        assertThat(redisTemplate.hasKey(lockKey)).isFalse();
    }

    @Test
    @DisplayName("계산이 락 대기 시간을 넘기면, 기다리던 요청은 계산하지 않고 빈 결과를 받는다 - D4")
    void waitersGiveUpWithEmptyResult() throws Exception {
        SlowCalculation calculation = new SlowCalculation(Duration.ofMillis(1500));
        PopularServiceImpl service = new PopularServiceImpl(redisTemplate, objectMapper, calculation, redissonClient);
        service.lockWaitTime = Duration.ofMillis(200);

        List<PopularKeywordResponse> responses = requestConcurrently(service);

        assertThat(calculation.calls.get()).isEqualTo(1);
        assertThat(responses).filteredOn(r -> r.equals(calculation.result)).hasSize(1);
        assertThat(responses).filteredOn(r -> r.keywords().isEmpty()).hasSize(REQUESTS - 1);
    }

    @Test
    @DisplayName("락 대기 중 인터럽트되면 Redis를 다시 읽지 않고 빈 결과를 반환한다 - D4, 리뷰 R1-1")
    void interruptedWaiterReturnsEmptyWithRealRedis() throws Exception {
        // 실제 스레드 인터럽트는 타이밍에 따라 흔들리므로, 락만 mock으로 두고 대기 중 인터럽트를 만든다
        // Redis는 실제 연결을 써야 인터럽트 상태에서 Redis 읽기가 실패하는 문제를 잡을 수 있다
        RLock interruptedLock = mock(RLock.class);
        when(interruptedLock.tryLock(anyLong(), eq(TimeUnit.MILLISECONDS))).thenThrow(new InterruptedException());
        RedissonClient interruptingClient = mock(RedissonClient.class);
        when(interruptingClient.getLock(lockKey)).thenReturn(interruptedLock);

        SlowCalculation calculation = new SlowCalculation(Duration.ZERO);
        PopularServiceImpl service = new PopularServiceImpl(redisTemplate, objectMapper, calculation, interruptingClient);

        try {
            PopularKeywordResponse response = service.getPopularKeywordsAndProducts(10, NOW);

            assertThat(response.keywords()).isEmpty();
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
            assertThat(calculation.calls.get()).isZero();
        } finally {
            // 다음 테스트에 인터럽트 상태가 남지 않게 지운다
            Thread.interrupted();
        }
    }

    /** 요청 REQUESTS개를 같은 순간에 보내고 응답을 모은다 */
    private List<PopularKeywordResponse> requestConcurrently(PopularServiceImpl service) throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(REQUESTS);
        CountDownLatch ready = new CountDownLatch(REQUESTS);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<PopularKeywordResponse>> futures = new ArrayList<>();
            for (int i = 0; i < REQUESTS; i++) {
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    start.await();
                    return service.getPopularKeywordsAndProducts(10, NOW);
                }));
            }
            ready.await();
            start.countDown();

            List<PopularKeywordResponse> responses = new ArrayList<>();
            for (Future<PopularKeywordResponse> future : futures) {
                responses.add(future.get(10, TimeUnit.SECONDS));
            }
            return responses;
        } finally {
            executor.shutdownNow();
        }
    }

    /** 호출 수를 세고, 정해진 시간 동안 계산한 뒤 실제 계산처럼 결과 캐시에 저장하는 가짜 계산 서비스 */
    private class SlowCalculation implements PopularCalculationService {

        private final Duration duration;
        private final AtomicInteger calls = new AtomicInteger();
        private final PopularKeywordResponse result;

        SlowCalculation(Duration duration) {
            this.duration = duration;
            this.result = new PopularKeywordResponse(hour.substring(8), List.of(
                    new PopularResponse("1", "나이키", List.of())));
        }

        @Override
        public PopularKeywordResponse calculateAndCacheResult(String key) {
            calls.incrementAndGet();
            try {
                Thread.sleep(duration.toMillis());
                redisTemplate.opsForValue().set(PopularRedisKeys.result(key), objectMapper.writeValueAsString(result));
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
            return result;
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
}
