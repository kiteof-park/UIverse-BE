package com.jishop.popular.service;


import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jishop.popular.PopularRedisKeys;
import com.jishop.popular.dto.PopularKeywordResponse;
import com.jishop.popular.dto.PopularResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.TimeUnit;


/**
 * 인기 검색어 조회 서비스
 * 이 클래스는 DB를 직접 쓰지 않으므로 트랜잭션을 열지 않는다.
 * 계산 서비스가 자기 트랜잭션을 열고 커밋하므로, 락 안에서 "계산 → 커밋 → 락 해제" 순서가 된다.
 * 락을 기다리는 동안에는 트랜잭션과 DB 커넥션을 잡지 않는다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PopularServiceImpl implements PopularService {

    private final RedisTemplate<String, Object> redisTemplate;
    private final ObjectMapper objectMapper;
    private final PopularCalculationService popularCalculationService;
    private final RedissonClient redissonClient;

    /**
     * 계산 락을 기다리는 최대 시간
     * 넘기면 계산하지 않고 빈 결과를 반환한다.
     * 5초는 실측하지 않은 임시값이다.
     * 계산 시간은 계산 서비스의 "인기 검색어 계산 완료" 로그로 확인해 조정한다.
     * 테스트에서 줄일 수 있게 final이 아니다.
     */
    Duration lockWaitTime = Duration.ofSeconds(5);

    /**
     * 쇼핑몰 메인 페이지에서 5위까지의 인기검색어와 인기상품리스트 반환
     * @return 결과
     */
    @Override
    public PopularKeywordResponse getTop5PopularKeywordsAndProducts() {
        return getPopularKeywordsAndProducts(5);
    }

    /**
     * 쇼핑몰 랭킹 디테일 페이지에서 10까지의 인기검색어와 인기상품리스트 반환
     * @return 결과
     */
    @Override
    public PopularKeywordResponse getTop10PopularKeywordsAndProducts() {
        return getPopularKeywordsAndProducts(10);
    }

    /**
     * 인기 검색어와 검색어별 인기 상품 리스트를 반환하는 메서드
     * @return 결과
     */
    @Override
    public PopularKeywordResponse getPopularKeywordsAndProducts(int limit){
        return getPopularKeywordsAndProducts(limit, LocalDateTime.now());
    }

    /**
     * 조회 시각을 받아 직전 시간대 결과를 반환
     * 테스트가 시각을 고정할 수 있게 나눴다.
     *
     * @param limit 반환할 검색어 수
     * @param now   조회 시각
     * @return 결과
     */
    PopularKeywordResponse getPopularKeywordsAndProducts(int limit, LocalDateTime now){
        String previousHourKey = PopularRedisKeys.hour(now.minusHours(1));

        // 캐시 히트 시 수행
        PopularKeywordResponse cached = readCachedResult(previousHourKey);
        if(cached != null){
            return limitKeywords(cached, limit);
        }
        // 캐시 미스 시 수행
        return limitKeywords(calculateWithLock(previousHourKey), limit);
    }

    /**
     * 캐시 미스 때 한 요청만 계산하도록 분산 락을 잡고 계산
     * 락을 기다린 요청은 앞선 요청이 저장한 캐시를 다시 읽어 계산하지 않는다.
     * 대기 시간 안에 락을 못 잡으면 캐시를 한 번 더 읽고, 없으면 빈 결과를 반환한다.
     * 대기 중 인터럽트되면 캐시를 읽지 않고 바로 빈 결과를 반환한다.
     *
     * @param hour  결과 시간대(yyyyMMddHH)
     * @return 인기검색어와 인기상품 리스트 (전체 10개)
     */
    private PopularKeywordResponse calculateWithLock(String hour) {
        // 점유 시간을 주지 않아 watchdog이 계산이 끝날 때까지 락을 연장한다
        RLock lock = redissonClient.getLock(PopularRedisKeys.lock(hour));

        boolean locked;
        try {
            locked = lock.tryLock(lockWaitTime.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            // 인터럽트 상태를 복원한 스레드에서는 동기 Redis 명령이 예외를 던진다
            // 그래서 캐시를 다시 읽지 않고 바로 빈 결과를 반환한다
            Thread.currentThread().interrupt();
            log.warn("인기 검색어 계산 락 대기 중 인터럽트 : {}", hour);
            return emptyResult(hour);
        }

        // 대기 시간 초과: 그사이 앞선 요청이 저장한 캐시가 있으면 쓴다
        if (!locked) {
            log.warn("인기 검색어 계산 락 대기 시간 초과 : {}", hour);
            PopularKeywordResponse cached = readCachedResult(hour);
            return cached != null ? cached : emptyResult(hour);
        }

        try {
            // 기다리는 동안 앞선 요청이 계산을 끝냈으면 그 결과를 쓴다
            PopularKeywordResponse cached = readCachedResult(hour);
            if (cached != null) {
                return cached;
            }
            return popularCalculationService.calculateAndCacheResult(hour);
        } finally {
            lock.unlock();
        }
    }

    /**
     * 결과 캐시를 읽는다. 없거나 역직렬화에 실패하면 null
     */
    private PopularKeywordResponse readCachedResult(String hour) {
        String cachedResult = (String) redisTemplate.opsForValue().get(PopularRedisKeys.result(hour));
        if (cachedResult == null) {
            return null;
        }
        try {
            return objectMapper.readValue(cachedResult, PopularKeywordResponse.class);
        } catch (JsonProcessingException e) {
            log.error("캐시된 인기 검색어 결과 역직렬화 실패", e);
            return null;
        }
    }

    /** 계산 결과와 같은 형식(time은 시간대의 HH)의 빈 결과 */
    private PopularKeywordResponse emptyResult(String hour) {
        return new PopularKeywordResponse(hour.substring(hour.length() - 2), List.of());
    }

    private PopularKeywordResponse limitKeywords(PopularKeywordResponse response, int limit) {
        List<PopularResponse> limitedKeywords = response.keywords().stream()
                .limit(limit)
                .toList();
        return new PopularKeywordResponse(response.time(), limitedKeywords);
    }
}
