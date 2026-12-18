package com.jishop.productscore.service;

import com.jishop.order.repository.OrderDetailRepository;
import com.jishop.product.domain.Product;
import com.jishop.productscore.domain.ProductScore;
import com.jishop.productscore.repository.ProductScoreRepository;
import com.jishop.reviewproduct.repository.ReviewProductRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 상품 점수 계산 단위 테스트
 * D10(리뷰 수 저장 누락)
 */
@ExtendWith(MockitoExtension.class)
class ProductScoreServiceImplTest {

    @Mock
    private ProductScoreRepository productScoreRepository;
    @Mock
    private OrderDetailRepository orderDetailRepository;
    @Mock
    private ReviewProductRepository reviewProductRepository;
    @InjectMocks
    private ProductScoreServiceImpl productScoreService;

    @Test
    @DisplayName("점수 계산 결과에 리뷰 수를 담는다 - D10")
    void calculatedScoreKeepsReviewCount() {
        Product product = mock(Product.class);
        when(product.getId()).thenReturn(1L);
        when(reviewProductRepository.countReviewsByProductId(1L)).thenReturn(7);
        when(reviewProductRepository.getReviewRatingByProductId(1L)).thenReturn(new BigDecimal("4.5"));

        ProductScore score = productScoreService.calculateScore(product);

        assertThat(score.getReviewCount()).isEqualTo(7);
        // 리뷰 수 점수는 원래도 맞게 계산됐다 (7 / 50 × 10 = 1.4)
        assertThat(score.getReviewCountScore()).isEqualByComparingTo("1.4");
    }
}
