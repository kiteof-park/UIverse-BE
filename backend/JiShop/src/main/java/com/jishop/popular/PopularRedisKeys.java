package com.jishop.popular;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.temporal.ChronoField;

/**
 * 인기 검색어 Redis 키와 수명을 한곳에서 관리
 * 키 접두어는 이 클래스에서만 붙인다.
 * 다른 클래스는 시간 문자열(yyyyMMddHH)만 주고받는다.
 */
public final class PopularRedisKeys {

    /** 검색어 ZSet(메인 키·gap 키)의 수명 */
    public static final Duration KEYWORD_TTL = Duration.ofHours(2);

    /** 결과 캐시를 제공 시간대가 끝난 뒤에도 남겨 둘 여유 시간 */
    private static final Duration RESULT_EXPIRE_MARGIN = Duration.ofMinutes(10);

    private static final String MAIN_KEY_PREFIX = "popular_keywords:";
    private static final String GAP_KEY_PREFIX = "popular_keywords_gap:";
    private static final String RESULT_KEY_PREFIX = "popular_result:";
    private static final String LOCK_KEY_PREFIX = "popular_lock:";

    private static final DateTimeFormatter HOUR_FORMAT = new DateTimeFormatterBuilder()
            .appendPattern("yyyyMMddHH")
            .parseDefaulting(ChronoField.MINUTE_OF_HOUR, 0)
            .toFormatter();

    private PopularRedisKeys() {
    }

    /** 시각을 시간 문자열(yyyyMMddHH)로 변환 */
    public static String hour(LocalDateTime time) {
        return time.format(HOUR_FORMAT);
    }

    /** H시 00~55분 검색 횟수를 저장하는 ZSet 키 */
    public static String main(String hour) {
        return MAIN_KEY_PREFIX + hour;
    }

    /** H시 56~59분 검색 횟수를 저장하는 ZSet 키 (다음 시간대 계산에 병합) */
    public static String gap(String hour) {
        return GAP_KEY_PREFIX + hour;
    }

    /** H시 검색어로 계산한 인기 검색어·상품 결과 캐시 키 */
    public static String result(String hour) {
        return RESULT_KEY_PREFIX + hour;
    }

    /** H시 결과 캐시가 없을 때 한 요청만 계산하도록 잡는 분산 락 키 */
    public static String lock(String hour) {
        return LOCK_KEY_PREFIX + hour;
    }

    /**
     * H시 결과 캐시의 만료 시각
     * H시 결과는 H+1시 동안 제공되므로, H+2시 정각에 여유 시간을 더한 시각에 만료한다.
     * 계산 시각(사전 계산 H:56, 캐시 미스 재계산 H+1:xx)과 관계없이 같은 시각이 나온다.
     */
    public static Instant resultExpireAt(String hour) {
        return LocalDateTime.parse(hour, HOUR_FORMAT)
                .plusHours(2)
                .plus(RESULT_EXPIRE_MARGIN)
                .atZone(ZoneId.systemDefault())
                .toInstant();
    }
}
