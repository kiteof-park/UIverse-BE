package com.jishop.popular.scheduler;

import com.jishop.popular.PopularRedisKeys;
import com.jishop.popular.service.PopularCalculationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.concurrent.TimeUnit;


@Slf4j
@Component
@RequiredArgsConstructor
public class PopularProductScoreScheduler {

    private final RedisTemplate<String, Object> redisTemplate;
    private final PopularCalculationService popularCalculationService;
    private final RedissonClient redissonClient;

    /** 매시 56분 10초. 검색 저장은 56분부터 gap 키로 가므로, 10초는 55분대 저장이 도착할 여유 시간이다. */
    static final String CRON = "10 56 * * * *";

    /**
     * 매 시간마다 Redis에 저장된 인기 검색어를 바탕으로 연관 상품 점수를 계산하는 스케줄러
     * 55분까지 입력된 검색어를 현재 시간대의 인기 검색어로 처리하고,
     * 56분부터는 인기 검색어에 해당하는 인기 상품 리스트를 반환하기 위해 상품 점수를 계산하는 시간으로 스케줄러 처리
     * 55분대에 시각을 정한 검색 저장이 늦게 도착해도 반영되도록 56분 10초에 마감한다.
     */
    @Scheduled(cron = PopularProductScoreScheduler.CRON)
    public void calculatePopularProductScore() {
        calculateAt(LocalDateTime.now());
    }

    /**
     * 서버가 여러 대여도 한 시간대의 병합·계산은 한 번만 한다.
     * 조회 API의 캐시 미스 계산(PopularServiceImpl)과 같은 락 키(popular_lock:{H})를 쓴다.
     * 락을 못 잡으면 다른 서버가 하고 있으므로 기다리지 않고 끝낸다.
     * 락을 잡았어도 결과가 이미 있으면, 먼저 시작한 서버가 끝낸 것이므로 끝낸다.
     *
     * @param now   스케줄러 실행 시각
     */
    void calculateAt(LocalDateTime now) {
        String currentHour = PopularRedisKeys.hour(now);
        // 점유 시간을 주지 않아 watchdog이 계산이 끝날 때까지 락을 연장한다
        RLock lock = redissonClient.getLock(PopularRedisKeys.lock(currentHour));

        boolean locked;
        try {
            locked = lock.tryLock(0, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("인기 검색어 스케줄러 락 획득 중 인터럽트 : {}", currentHour);
            return;
        }

        if (!locked) {
            log.info("다른 서버가 인기 검색어를 계산 중이라 건너뜀 : {}", currentHour);
            return;
        }

        try {
            if (Boolean.TRUE.equals(redisTemplate.hasKey(PopularRedisKeys.result(currentHour)))) {
                log.info("인기 검색어 결과가 이미 있어 건너뜀 : {}", currentHour);
                return;
            }
            mergeGapAndCalculate(now, currentHour);
        } finally {
            lock.unlock();
        }
    }

    /**
     * 이전 시간대 gap 키를 현재 시간대 메인 키에 먼저 병합한 뒤 계산한다.
     * H시 결과는 (H-1)시 56분 ~ H시 55분 검색을 집계한다.
     * 락을 잡은 서버만 부른다.
     */
    private void mergeGapAndCalculate(LocalDateTime now, String currentHour) {
        String mainKey = PopularRedisKeys.main(currentHour);
        String previousHourGapKey = PopularRedisKeys.gap(PopularRedisKeys.hour(now.minusHours(1)));

        // 이전 시간대 gapKey에 저장된 데이터가 있으면 현재 시간대 키와 병합
        // 계산보다 먼저 병합해야 gapKey의 검색어가 현재 시간대 계산에 반영된다
        Long gapCount = redisTemplate.opsForZSet().size(previousHourGapKey);

        if (gapCount != null && gapCount > 0) {
            redisTemplate.opsForZSet().unionAndStore(mainKey, previousHourGapKey, mainKey);
            // unionAndStore는 대상 키를 새로 써서 TTL이 사라지므로 다시 설정
            redisTemplate.expire(mainKey, PopularRedisKeys.KEYWORD_TTL);
            redisTemplate.delete(previousHourGapKey);
        }

        // 계산 서비스에는 접두어 없이 시간 문자열만 넘긴다
        popularCalculationService.calculateAndCacheResult(currentHour);
        log.info("상품 계산 및 캐시 저장 완료 : {}", mainKey);
    }
}
