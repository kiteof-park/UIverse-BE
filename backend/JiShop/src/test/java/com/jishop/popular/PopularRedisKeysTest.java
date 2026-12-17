package com.jishop.popular;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.time.ZoneId;

import static org.assertj.core.api.Assertions.assertThat;

class PopularRedisKeysTest {

    @Test
    @DisplayName("키 접두어는 한 번만 붙는다 - D1")
    void keysHaveSinglePrefix() {
        String hour = PopularRedisKeys.hour(LocalDateTime.of(2026, 12, 17, 12, 56));

        assertThat(hour).isEqualTo("2026121712");
        assertThat(PopularRedisKeys.main(hour)).isEqualTo("popular_keywords:2026121712");
        assertThat(PopularRedisKeys.gap(hour)).isEqualTo("popular_keywords_gap:2026121712");
        assertThat(PopularRedisKeys.result(hour)).isEqualTo("popular_result:2026121712");
    }

    @Test
    @DisplayName("H시 결과는 H+2시 10분에 만료된다 - D11")
    void resultExpiresAfterServingHour() {
        assertThat(PopularRedisKeys.resultExpireAt("2026121712"))
                .isEqualTo(LocalDateTime.of(2026, 12, 17, 14, 10)
                        .atZone(ZoneId.systemDefault()).toInstant());
    }

    @Test
    @DisplayName("결과 만료 시각은 날짜가 바뀌어도 맞게 계산된다 - D11")
    void resultExpireAtCrossesDay() {
        assertThat(PopularRedisKeys.resultExpireAt("2026123123"))
                .isEqualTo(LocalDateTime.of(2027, 1, 1, 1, 10)
                        .atZone(ZoneId.systemDefault()).toInstant());
    }
}
