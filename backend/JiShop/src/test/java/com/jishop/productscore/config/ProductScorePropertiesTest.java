package com.jishop.productscore.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * I5(정규화 상한 고정값) 설정 테스트
 * 앱 전체를 띄우지 않고, 점수 설정(ProductScoreConfig)만 올린 가벼운 Spring 컨텍스트로
 * 설정 파일 값이 ProductScoreProperties에 어떻게 채워지는지 확인한다.
 */
class ProductScorePropertiesTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(ProductScoreConfig.class);

    @Test
    @DisplayName("설정 파일에 값이 없으면 기존 상한(50·50·100)을 쓴다 - I5")
    void usesDefaultCapsWhenNotConfigured() {
        contextRunner.run(context -> {
            ProductScoreProperties properties = context.getBean(ProductScoreProperties.class);

            assertThat(properties.recentOrderCap()).isEqualTo(50);
            assertThat(properties.reviewCountCap()).isEqualTo(50);
            assertThat(properties.totalOrderCap()).isEqualTo(100);
        });
    }

    @Test
    @DisplayName("설정 파일 값으로 상한을 바꿀 수 있고, 넣지 않은 상한은 기본값을 쓴다 - I5")
    void overridesCapsFromConfiguration() {
        contextRunner
                .withPropertyValues("product-score.recent-order-cap=80", "product-score.total-order-cap=300")
                .run(context -> {
                    ProductScoreProperties properties = context.getBean(ProductScoreProperties.class);

                    assertThat(properties.recentOrderCap()).isEqualTo(80);
                    assertThat(properties.reviewCountCap()).isEqualTo(50);
                    assertThat(properties.totalOrderCap()).isEqualTo(300);
                });
    }

    @Test
    @DisplayName("상한이 0이면 0으로 나누게 되므로 앱이 뜨지 않는다 - I5")
    void rejectsZeroCap() {
        contextRunner
                .withPropertyValues("product-score.review-count-cap=0")
                .run(context -> {
                    assertThat(context).hasFailed();
                    // 다른 이유가 아니라 이 상한의 검증 때문에 실패했는지 본다
                    assertThat(context).getFailure().hasStackTraceContaining("reviewCountCap");
                });
    }

    @Test
    @DisplayName("상한이 음수면 앱이 뜨지 않는다 - I5")
    void rejectsNegativeCap() {
        contextRunner
                .withPropertyValues("product-score.total-order-cap=-1")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context).getFailure().hasStackTraceContaining("totalOrderCap");
                });
    }
}
