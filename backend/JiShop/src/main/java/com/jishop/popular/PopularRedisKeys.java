package com.jishop.popular;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * 인기 검색어 Redis 키와 수명을 한곳에서 관리
 * 키 접두어는 이 클래스에서만 붙인다.
 * 다른 클래스는 시간 문자열(yyyyMMddHH)만 주고받는다.
 */
public final class PopularRedisKeys {

    /** 검색어 ZSet(메인 키·gap 키)의 수명 */
    public static final Duration KEYWORD_TTL = Duration.ofHours(2);

    private static final String MAIN_KEY_PREFIX = "popular_keywords:";
    private static final String GAP_KEY_PREFIX = "popular_keywords_gap:";
    private static final String RESULT_KEY_PREFIX = "popular_result:";

    private static final DateTimeFormatter HOUR_FORMAT = DateTimeFormatter.ofPattern("yyyyMMddHH");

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
}
