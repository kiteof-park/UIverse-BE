package com.jishop.popular.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jishop.popular.dto.PopularProductResponse;
import com.jishop.product.domain.Product;
import com.jishop.product.repository.ProductRepository;
import com.jishop.productscore.domain.ProductScore;
import com.jishop.productscore.service.ProductScoreService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.RedisTemplate;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/**
 * 인기 상품 고르기(findPopularProductsByKeyword) 단위 테스트
 * D7(브랜드 분기 미실행), D5(0점 판정 참조 비교), I3(FULLTEXT 입력 처리)
 */
@ExtendWith(MockitoExtension.class)
class PopularProductSelectionTest {

    @Mock
    private RedisTemplate<String, Object> redisTemplate;
    @Mock
    private ProductRepository productRepository;
    @Mock
    private ProductScoreService productScoreService;

    private PopularCalculationServiceImpl calculationService;

    @BeforeEach
    void setUp() {
        calculationService = new PopularCalculationServiceImpl(
                redisTemplate, productRepository, productScoreService, new ObjectMapper());
    }

    @Test
    @DisplayName("브랜드명과 정확히 같은 검색어는 + 없이 브랜드를 비교하고 브랜드 상품을 후보로 쓴다 - D7")
    void brandKeywordUsesBrandPath() {
        when(productRepository.existsPopularCandidateByBrand("나이키")).thenReturn(true);
        when(productRepository.findPopularCandidatesByBrand("나이키")).thenReturn(List.of());
        when(productScoreService.calculateAndUpdateScore(List.of())).thenReturn(List.of());

        calculationService.findPopularProductsByKeyword("나이키", 4);

        verify(productRepository).findPopularCandidatesByBrand("나이키");
        verify(productRepository, never()).findPopularCandidatesByFulltext(anyString());
    }

    @Test
    @DisplayName("여러 단어 브랜드명도 원래 검색어 그대로 비교한다 - D7")
    void multiWordBrandKeywordUsesOriginalKeyword() {
        when(productRepository.existsPopularCandidateByBrand("New Balance")).thenReturn(true);
        when(productRepository.findPopularCandidatesByBrand("New Balance")).thenReturn(List.of());
        when(productScoreService.calculateAndUpdateScore(List.of())).thenReturn(List.of());

        calculationService.findPopularProductsByKeyword("New Balance", 4);

        verify(productRepository).existsPopularCandidateByBrand("New Balance");
        verify(productRepository).findPopularCandidatesByBrand("New Balance");
    }

    @Test
    @DisplayName("브랜드가 아니면 FULLTEXT 호출 직전에만 단어마다 +를 붙인다 - D7")
    void nonBrandKeywordUsesFulltextWithPlus() {
        when(productRepository.existsPopularCandidateByBrand("나이키 에어")).thenReturn(false);
        when(productRepository.findPopularCandidatesByFulltext("+나이키 +에어")).thenReturn(List.of());
        when(productScoreService.calculateAndUpdateScore(List.of())).thenReturn(List.of());

        calculationService.findPopularProductsByKeyword("나이키 에어", 4);

        verify(productRepository).findPopularCandidatesByFulltext("+나이키 +에어");
        verify(productRepository, never()).findPopularCandidatesByBrand(anyString());
    }

    @Test
    @DisplayName("FULLTEXT 후보도 검색어 저장과 같은 변환으로 연산자 문자를 지운다 - I3")
    void fulltextKeywordRemovesOperatorCharacters() {
        when(productRepository.existsPopularCandidateByBrand("(가방")).thenReturn(false);
        when(productRepository.findPopularCandidatesByFulltext("+가방")).thenReturn(List.of());
        when(productScoreService.calculateAndUpdateScore(List.of())).thenReturn(List.of());

        calculationService.findPopularProductsByKeyword("(가방", 4);

        verify(productRepository).findPopularCandidatesByFulltext("+가방");
    }

    @Test
    @DisplayName("후보가 모두 0점이면 계산으로 만든 0이어도 조회수 순으로 고른다 - D5")
    void allZeroScoresFallBackToViewCount() {
        Product few = product(1L, 5);
        Product many = product(2L, 30);
        Product middle = product(3L, 10);
        List<Product> products = List.of(few, many, middle);
        when(productRepository.existsPopularCandidateByBrand("가방")).thenReturn(false);
        when(productRepository.findPopularCandidatesByFulltext("+가방")).thenReturn(products);
        // 실제 점수처럼 계산(multiply)으로 만든 0. BigDecimal.ZERO와 값은 같고 객체는 다르다
        when(productScoreService.calculateAndUpdateScore(products)).thenReturn(List.of(
                score(few, calculatedZero()), score(many, calculatedZero()), score(middle, calculatedZero())));

        List<PopularProductResponse> result = calculationService.findPopularProductsByKeyword("가방", 4);

        assertThat(result).extracting(PopularProductResponse::productId).containsExactly(2L, 3L, 1L);
    }

    @Test
    @DisplayName("0점이 아닌 후보가 있으면 점수 순으로 고른다")
    void nonZeroScoresUseWeightedScore() {
        Product low = product(1L, 100);
        Product high = product(2L, 1);
        List<Product> products = List.of(low, high);
        when(productRepository.existsPopularCandidateByBrand("가방")).thenReturn(false);
        when(productRepository.findPopularCandidatesByFulltext("+가방")).thenReturn(products);
        when(productScoreService.calculateAndUpdateScore(products)).thenReturn(List.of(
                score(low, calculatedZero()), score(high, new BigDecimal("2.5"))));

        List<PopularProductResponse> result = calculationService.findPopularProductsByKeyword("가방", 4);

        assertThat(result).extracting(PopularProductResponse::productId).containsExactly(2L, 1L);
    }

    private static BigDecimal calculatedZero() {
        return new BigDecimal("0.0").multiply(new BigDecimal("0.40"));
    }

    private static Product product(Long id, int viewCount) {
        Product product = mock(Product.class, RETURNS_DEEP_STUBS);
        lenient().when(product.getId()).thenReturn(id);
        lenient().when(product.getProductViewCount()).thenReturn(viewCount);
        return product;
    }

    private static ProductScore score(Product product, BigDecimal weightedScore) {
        return ProductScore.builder()
                .product(product)
                .reviewRating(BigDecimal.ZERO)
                .weightedScore(weightedScore)
                .build();
    }
}
