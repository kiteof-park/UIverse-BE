package com.jishop.productscore.config;

import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * 인기 상품 점수의 정규화 상한
 * 주문·리뷰 수를 0~10점으로 바꿀 때, 상한 이상은 만점(10점)으로 본다.
 * 설정 파일에 값이 없으면 기본값(50·50·100)을 쓴다.
 * 바꾸려면 설정 파일에 product-score.recent-order-cap 같은 키를 넣는다.
 *
 * 기본값은 실제 데이터 분포 없이 정한 값이다(I5).
 * 운영한다면 지표별 분포(예: 상위 10% 지점의 값)를 보고 정한다.
 *
 * @param recentOrderCap 최근 1달 주문 수 상한
 * @param reviewCountCap 리뷰 수 상한
 * @param totalOrderCap  전체 주문 수 상한
 */
@Validated
@ConfigurationProperties(prefix = "product-score")
public record ProductScoreProperties(
        // 0이면 0으로 나누게 되고 음수는 뜻이 없어서, 1 이상만 받는다
        @Positive @DefaultValue("50") int recentOrderCap,
        @Positive @DefaultValue("50") int reviewCountCap,
        @Positive @DefaultValue("100") int totalOrderCap
) {
}
