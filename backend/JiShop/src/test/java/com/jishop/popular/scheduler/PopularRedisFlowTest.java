package com.jishop.popular.scheduler;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jishop.config.RedisConfig;
import com.jishop.popular.PopularRedisKeys;
import com.jishop.popular.dto.PopularKeywordResponse;
import com.jishop.popular.dto.PopularResponse;
import com.jishop.popular.service.PopularCalculationService;
import com.jishop.popular.service.PopularCalculationServiceImpl;
import com.jishop.product.repository.ProductRepository;
import com.jishop.productscore.service.ProductScoreService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.redisson.Redisson;
import org.redisson.api.RedissonClient;
import org.redisson.config.Config;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.RedisTemplate;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.fail;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 실제 Redis로 인기 검색어 사전 계산의 데이터 흐름을 확인한다(R1-2).
 * Spring 컨텍스트는 띄우지 않고, localhost:6379의 Redis에 직접 연결한다.
 * Redis가 없으면 건너뛰지 않고 실패한다.
 * 다른 데이터와 섞이지 않도록 2099년 시간대 키만 쓰고, 테스트마다 지운다.
 */
class PopularRedisFlowTest {

    private static final String HOUR = "2099010112";
    private static final String PREVIOUS_HOUR = "2099010111";
    private static final LocalDateTime RUN_AT = LocalDateTime.of(2099, 1, 1, 12, 56, 10);

    private static final String MAIN_KEY = PopularRedisKeys.main(HOUR);
    private static final String PREVIOUS_GAP_KEY = PopularRedisKeys.gap(PREVIOUS_HOUR);
    private static final String RESULT_KEY = PopularRedisKeys.result(HOUR);

    private static LettuceConnectionFactory connectionFactory;
    private static RedisTemplate<String, Object> redisTemplate;
    private static RedissonClient redissonClient;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private PopularCalculationServiceImpl calculationService;
    private PopularProductScoreScheduler scheduler;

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
        deleteKeys();
        // 상품 조회는 이 테스트의 관심사가 아니므로 빈 결과를 돌려주는 mock을 쓴다
        calculationService = new PopularCalculationServiceImpl(
                redisTemplate, mock(ProductRepository.class), mock(ProductScoreService.class), objectMapper);
        scheduler = new PopularProductScoreScheduler(redisTemplate, calculationService, redissonClient);

        // 11시 56~59분 검색(gap11)과 12시 00~55분 검색(메인12)
        redisTemplate.opsForZSet().add(PREVIOUS_GAP_KEY, "+나이키", 3);
        redisTemplate.opsForZSet().add(PREVIOUS_GAP_KEY, "+아디다스", 1);
        redisTemplate.opsForZSet().add(MAIN_KEY, "+나이키", 2);
        redisTemplate.opsForZSet().add(MAIN_KEY, "+퓨마", 4);
    }

    @AfterEach
    void tearDown() {
        deleteKeys();
    }

    @Test
    @DisplayName("이전 시간대 gap 점수가 합산되어 결과 순위에 반영된다 - D3")
    void mergedGapScoresAppearInResult() throws Exception {
        scheduler.calculateAt(RUN_AT);

        assertThat(keywordsOf(cachedResult())).containsExactly("나이키", "퓨마", "아디다스");
        assertThat(redisTemplate.opsForZSet().score(MAIN_KEY, "+나이키")).isEqualTo(5.0);
    }

    @Test
    @DisplayName("병합한 메인 키에 TTL이 있고 이전 gap 키는 지워진다 - D2")
    void mergedMainKeyKeepsTtl() {
        scheduler.calculateAt(RUN_AT);

        Long ttl = redisTemplate.getExpire(MAIN_KEY, TimeUnit.SECONDS);
        assertThat(ttl).isBetween(1L, PopularRedisKeys.KEYWORD_TTL.getSeconds());
        assertThat(redisTemplate.hasKey(PREVIOUS_GAP_KEY)).isFalse();
    }

    @Test
    @DisplayName("결과 캐시는 실제 Redis에서 H+2시 10분에 만료되도록 설정된다 - D11")
    void resultExpiresAtEndOfServingHour() {
        scheduler.calculateAt(RUN_AT);

        Instant expireAt = PopularRedisKeys.resultExpireAt(HOUR);
        long expected = Duration.between(Instant.now(), expireAt).getSeconds();
        Long ttl = redisTemplate.getExpire(RESULT_KEY, TimeUnit.SECONDS);
        assertThat(ttl).isBetween(expected - 5, expected + 5);
    }

    @Test
    @DisplayName("병합 뒤 계산이 실패해도 메인 키에 데이터가 남아 캐시 미스 재계산으로 복구된다 - R1-2")
    void recoversAfterCalculationFailure() throws Exception {
        PopularCalculationService failing = mock(PopularCalculationService.class);
        when(failing.calculateAndCacheResult(HOUR)).thenThrow(new IllegalStateException("계산 실패"));
        PopularProductScoreScheduler failingScheduler = new PopularProductScoreScheduler(redisTemplate, failing, redissonClient);

        assertThatThrownBy(() -> failingScheduler.calculateAt(RUN_AT))
                .isInstanceOf(IllegalStateException.class);

        // 병합은 끝났고 결과는 아직 없다
        assertThat(redisTemplate.hasKey(RESULT_KEY)).isFalse();
        assertThat(redisTemplate.hasKey(PREVIOUS_GAP_KEY)).isFalse();
        assertThat(redisTemplate.opsForZSet().score(MAIN_KEY, "+나이키")).isEqualTo(5.0);

        // 조회 API의 캐시 미스 경로(PopularServiceImpl)가 하는 호출
        PopularKeywordResponse recovered = calculationService.calculateAndCacheResult(HOUR);

        assertThat(keywordsOf(recovered)).containsExactly("나이키", "퓨마", "아디다스");
        assertThat(keywordsOf(cachedResult())).containsExactly("나이키", "퓨마", "아디다스");
    }

    @Test
    @DisplayName("같은 시간대를 다시 계산해도 gap 점수가 중복 합산되지 않는다")
    void rerunDoesNotDoubleCountGap() {
        scheduler.calculateAt(RUN_AT);
        scheduler.calculateAt(RUN_AT);

        assertThat(redisTemplate.opsForZSet().score(MAIN_KEY, "+나이키")).isEqualTo(5.0);
        assertThat(redisTemplate.opsForZSet().score(MAIN_KEY, "+아디다스")).isEqualTo(1.0);
    }

    private PopularKeywordResponse cachedResult() throws Exception {
        String cached = (String) redisTemplate.opsForValue().get(RESULT_KEY);
        assertThat(cached).as("결과 캐시 " + RESULT_KEY).isNotNull();
        return objectMapper.readValue(cached, PopularKeywordResponse.class);
    }

    private static List<String> keywordsOf(PopularKeywordResponse response) {
        return response.keywords().stream().map(PopularResponse::keyword).toList();
    }

    private static void deleteKeys() {
        redisTemplate.delete(List.of(MAIN_KEY, PREVIOUS_GAP_KEY, RESULT_KEY, PopularRedisKeys.lock(HOUR)));
    }
}
