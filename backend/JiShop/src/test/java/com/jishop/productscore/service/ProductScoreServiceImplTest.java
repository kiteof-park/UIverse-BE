package com.jishop.productscore.service;

import com.jishop.order.repository.OrderDetailRepository;
import com.jishop.order.repository.OrderDetailRepository.ProductOrderCount;
import com.jishop.product.domain.Product;
import com.jishop.productscore.config.ProductScoreProperties;
import com.jishop.productscore.dto.ProductScoreResult;
import com.jishop.reviewproduct.repository.ReviewProductRepository;
import com.jishop.reviewproduct.repository.ReviewProductRepository.ProductReviewStat;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 상품 점수 계산 단위 테스트
 * D10(리뷰 수 저장 누락), I2(GET 요청의 조회 비용과 쓰기 작업), I5(정규화 상한 고정값)
 */
@ExtendWith(MockitoExtension.class)
class ProductScoreServiceImplTest {

    @Mock
    private OrderDetailRepository orderDetailRepository;
    @Mock
    private ReviewProductRepository reviewProductRepository;

    /** 설정 파일에 값이 없을 때의 기본 상한(최근 주문 50, 리뷰 수 50, 전체 주문 100) */
    private static final ProductScoreProperties DEFAULT_CAPS = new ProductScoreProperties(50, 50, 100);

    private ProductScoreServiceImpl productScoreService;

    @BeforeEach
    void setUp() {
        productScoreService = new ProductScoreServiceImpl(orderDetailRepository, reviewProductRepository, DEFAULT_CAPS);
    }

    @Test
    @DisplayName("점수 계산 결과에 리뷰 수를 담는다 - D10")
    void calculatedScoreKeepsReviewCount() {
        Product product = product(1L);
        when(reviewProductRepository.findReviewStatsByProductIds(List.of(1L)))
                .thenReturn(List.of(reviewStat(1L, "4.5", 7)));

        ProductScoreResult score = productScoreService.calculateScores(List.of(product)).get(0);

        assertThat(score.reviewCount()).isEqualTo(7);
        // 리뷰 수 점수는 원래도 맞게 계산됐다 (7 / 50 × 10 = 1.4)
        assertThat(score.reviewCountScore()).isEqualByComparingTo("1.4");
    }

    @Test
    @DisplayName("점수 공식은 그대로다: 4개 지표를 0~10으로 정규화해 40·25·20·15%로 더한다 - I2")
    void weightedScoreUsesSameFormula() {
        Product product = product(1L);
        when(orderDetailRepository.countRecentOrdersByProductIds(any(), any(LocalDateTime.class)))
                .thenReturn(List.of(orderCount(1L, 20)));
        when(orderDetailRepository.countTotalOrdersByProductIds(any()))
                .thenReturn(List.of(orderCount(1L, 30)));
        when(reviewProductRepository.findReviewStatsByProductIds(any()))
                .thenReturn(List.of(reviewStat(1L, "4.5", 7)));

        ProductScoreResult score = productScoreService.calculateScores(List.of(product)).get(0);

        // 최근 20/50 → 4.0, 평점 4.5×2 → 9.0, 리뷰 7/50 → 1.4, 전체 30/100 → 3.0
        assertThat(score.recentOrderScore()).isEqualByComparingTo("4.0");
        assertThat(score.reviewRatingScore()).isEqualByComparingTo("9.0");
        assertThat(score.totalOrderScore()).isEqualByComparingTo("3.0");
        // 4.0×0.40 + 9.0×0.25 + 1.4×0.20 + 3.0×0.15 = 1.6 + 2.25 + 0.28 + 0.45
        assertThat(score.weightedScore()).isEqualByComparingTo("4.58");
    }

    @Test
    @DisplayName("정규화 상한은 설정값을 쓴다: 상한을 바꾸면 같은 주문·리뷰 수의 점수가 바뀐다 - I5")
    void normalizationUsesConfiguredCaps() {
        // 기본 상한(50·50·100)이었다면 4.0, 1.4, 3.0이 나오는 값이다(weightedScoreUsesSameFormula)
        ProductScoreServiceImpl service = new ProductScoreServiceImpl(
                orderDetailRepository, reviewProductRepository, new ProductScoreProperties(20, 14, 300));
        Product product = product(1L);
        when(orderDetailRepository.countRecentOrdersByProductIds(any(), any(LocalDateTime.class)))
                .thenReturn(List.of(orderCount(1L, 20)));
        when(orderDetailRepository.countTotalOrdersByProductIds(any()))
                .thenReturn(List.of(orderCount(1L, 30)));
        when(reviewProductRepository.findReviewStatsByProductIds(any()))
                .thenReturn(List.of(reviewStat(1L, "4.5", 7)));

        ProductScoreResult score = service.calculateScores(List.of(product)).get(0);

        // 최근 20/20 → 10.0, 리뷰 7/14 → 5.0, 전체 30/300 → 1.0. 평점(4.5×2 → 9.0)은 상한이 없어 그대로다
        assertThat(score.recentOrderScore()).isEqualByComparingTo("10.0");
        assertThat(score.reviewCountScore()).isEqualByComparingTo("5.0");
        assertThat(score.totalOrderScore()).isEqualByComparingTo("1.0");
        assertThat(score.reviewRatingScore()).isEqualByComparingTo("9.0");
        // 10.0×0.40 + 9.0×0.25 + 5.0×0.20 + 1.0×0.15 = 4.0 + 2.25 + 1.0 + 0.15
        assertThat(score.weightedScore()).isEqualByComparingTo("7.40");
    }

    @Test
    @DisplayName("주문·리뷰 조회 결과에 없는 상품은 모든 지표를 0으로 계산한다 - I2")
    void missingRowsBecomeZero() {
        Product sold = product(1L);
        Product empty = product(2L);
        when(orderDetailRepository.countRecentOrdersByProductIds(any(), any(LocalDateTime.class)))
                .thenReturn(List.of(orderCount(1L, 10)));
        when(orderDetailRepository.countTotalOrdersByProductIds(any())).thenReturn(List.of(orderCount(1L, 10)));
        when(reviewProductRepository.findReviewStatsByProductIds(any())).thenReturn(List.of());

        List<ProductScoreResult> scores = productScoreService.calculateScores(List.of(sold, empty));

        // 결과는 넘긴 상품 순서 그대로다
        assertThat(scores).extracting(ProductScoreResult::product).containsExactly(sold, empty);
        ProductScoreResult emptyScore = scores.get(1);
        assertThat(emptyScore.recentOrderCount()).isZero();
        assertThat(emptyScore.totalOrderCount()).isZero();
        assertThat(emptyScore.reviewCount()).isZero();
        assertThat(emptyScore.reviewRating()).isEqualByComparingTo("0");
        assertThat(emptyScore.weightedScore().signum()).isZero();
    }

    @Test
    @DisplayName("상품 수와 관계없이 주문량 2번·리뷰 1번만 조회한다 - I2")
    void queriesOncePerMetricForAllProducts() {
        List<Product> products = List.of(product(1L), product(2L), product(3L));

        productScoreService.calculateScores(products);

        verify(orderDetailRepository, times(1)).countRecentOrdersByProductIds(eqIds(1L, 2L, 3L), any(LocalDateTime.class));
        verify(orderDetailRepository, times(1)).countTotalOrdersByProductIds(eqIds(1L, 2L, 3L));
        verify(reviewProductRepository, times(1)).findReviewStatsByProductIds(eqIds(1L, 2L, 3L));
    }

    @Test
    @DisplayName("후보 상품이 없으면 DB를 조회하지 않는다 - I2")
    void emptyProductsSkipQueries() {
        assertThat(productScoreService.calculateScores(List.of())).isEmpty();

        verifyNoInteractions(orderDetailRepository, reviewProductRepository);
    }

    private static List<Long> eqIds(Long... ids) {
        return eq(List.of(ids));
    }

    private static Product product(Long id) {
        Product product = mock(Product.class);
        when(product.getId()).thenReturn(id);
        return product;
    }

    private static ProductOrderCount orderCount(Long productId, int count) {
        return new ProductOrderCount() {
            @Override
            public Long getProductId() {
                return productId;
            }

            @Override
            public Integer getOrderCount() {
                return count;
            }
        };
    }

    private static ProductReviewStat reviewStat(Long productId, String rating, int count) {
        return new ProductReviewStat() {
            @Override
            public Long getProductId() {
                return productId;
            }

            @Override
            public BigDecimal getReviewRating() {
                return new BigDecimal(rating);
            }

            @Override
            public Integer getReviewCount() {
                return count;
            }
        };
    }
}
