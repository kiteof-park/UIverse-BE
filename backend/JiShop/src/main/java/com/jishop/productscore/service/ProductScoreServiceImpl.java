package com.jishop.productscore.service;

import com.jishop.order.repository.OrderDetailRepository;
import com.jishop.order.repository.OrderDetailRepository.ProductOrderCount;
import com.jishop.product.domain.Product;
import com.jishop.productscore.config.ProductScoreProperties;
import com.jishop.productscore.dto.ProductScoreResult;
import com.jishop.reviewproduct.repository.ReviewProductRepository;
import com.jishop.reviewproduct.repository.ReviewProductRepository.ProductReviewStat;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class ProductScoreServiceImpl implements ProductScoreService {

    private final OrderDetailRepository orderDetailRepository;
    private final ReviewProductRepository reviewProductRepository;
    private final ProductScoreProperties scoreProperties;

    // 가중치 점수 상수 정의
    private static final BigDecimal ORDER_COUNT = new BigDecimal("0.40");
    private static final BigDecimal REVIEW_RATING = new BigDecimal("0.25");
    private static final BigDecimal REVIEW_COUNT = new BigDecimal("0.20");
    private static final BigDecimal TOTAL_ORDER = new BigDecimal("0.15");

    /**
     * 리스트로 전달받은 모든 상품의 점수를 계산
     * 주문량·리뷰는 상품마다 묻지 않고 상품id 목록으로 한 번에 조회한다(쿼리 3번).
     * 점수는 DB에 저장하지 않는다. 저장한 점수를 읽는 곳이 없다.
     * 상품 점수 계산에는 가중치를 적용
     *
     * @param products      점수를 계산할 상품 리스트
     * @return 상품별 점수 계산 결과 (products와 같은 순서)
     */
    @Override
    public List<ProductScoreResult> calculateScores(List<Product> products) {
        if (products.isEmpty()) {
            return List.of();
        }
        List<Long> productIds = products.stream().map(Product::getId).toList();
        LocalDateTime oneMonthAgo = LocalDateTime.now().minusMonths(1);

        // 최근 1달간 주문량, 전체 주문량, 리뷰 평점·리뷰 수
        // 결과에 없는 상품은 주문·리뷰가 없는 상품이라 0으로 계산한다
        Map<Long, Integer> recentOrderCounts = toOrderCountMap(
                orderDetailRepository.countRecentOrdersByProductIds(productIds, oneMonthAgo));
        Map<Long, Integer> totalOrderCounts = toOrderCountMap(
                orderDetailRepository.countTotalOrdersByProductIds(productIds));
        Map<Long, ProductReviewStat> reviewStats = reviewProductRepository.findReviewStatsByProductIds(productIds)
                .stream()
                .collect(Collectors.toMap(ProductReviewStat::getProductId, Function.identity()));

        return products.stream()
                .map(product -> {
                    Long productId = product.getId();
                    ProductReviewStat reviewStat = reviewStats.get(productId);
                    return calculateScore(
                            product,
                            safeInt(recentOrderCounts.get(productId)),
                            reviewStat == null ? BigDecimal.ZERO : safeDecimal(reviewStat.getReviewRating()),
                            reviewStat == null ? 0 : safeInt(reviewStat.getReviewCount()),
                            safeInt(totalOrderCounts.get(productId)));
                })
                .toList();
    }

    private Map<Long, Integer> toOrderCountMap(List<ProductOrderCount> orderCounts) {
        return orderCounts.stream()
                .collect(Collectors.toMap(ProductOrderCount::getProductId, ProductOrderCount::getOrderCount));
    }

    /**
     * 상품 점수 계산 메서드
     *
     * @param product           점수를 계산할 상품
     * @param recentOrderCount  최근 1달 주문량
     * @param reviewRating      리뷰 평점
     * @param reviewCount       리뷰 수
     * @param totalOrderCount   전체 주문량
     * @return 점수 계산 결과
     */
    private ProductScoreResult calculateScore(Product product, int recentOrderCount, BigDecimal reviewRating,
                                              int reviewCount, int totalOrderCount) {
        // 각 값들을 정규화(0.0 ~ 10.0 사이)
        // 주문·리뷰 수의 상한은 설정값이다(ProductScoreProperties, 기본 50·50·100)
        BigDecimal recentOrderScore = normalizeScore(recentOrderCount, scoreProperties.recentOrderCap());
        BigDecimal reviewRatingScore = reviewRating.multiply(BigDecimal.valueOf(2));
        BigDecimal reviewCountScore = normalizeScore(reviewCount, scoreProperties.reviewCountCap());
        BigDecimal totalOrderScore = normalizeScore(totalOrderCount, scoreProperties.totalOrderCap());

        // 상품의 최종 점수 계산(가중치 적용)
        BigDecimal weightedScore = recentOrderScore.multiply(ORDER_COUNT)
                .add(reviewRatingScore.multiply(REVIEW_RATING))
                .add(reviewCountScore.multiply(REVIEW_COUNT))
                .add(totalOrderScore.multiply(TOTAL_ORDER));

        return new ProductScoreResult(
                product,
                recentOrderCount,
                reviewRating,
                reviewCount,
                totalOrderCount,
                recentOrderScore,
                reviewRatingScore,
                reviewCountScore,
                totalOrderScore,
                weightedScore);
    }

    /**
     * 단순히 count된 값들을 정규화
     * 
     * @param value     정규화할 값
     * @param maxValue  최대 값
     * @return 정규화된 점수(0.0 ~ 10.0사이)
     */
    @Override
    public BigDecimal normalizeScore(int value, int maxValue) {
        return BigDecimal.valueOf(Math.min(value, maxValue) * 10.0 / maxValue)
                .setScale(1, RoundingMode.HALF_UP);
    }

    /**
     * repository에서 null을 반환할 경우 int로 처리
     * 
     * @param value     Integer값(null일 수 있음)
     * @return int값
     */
    private int safeInt(Integer value) {
        return value == null ? 0 : value;
    }

    /**
     * repository에서 null을 반환할 경우 BigDecimal로 처리
     * 
     * @param value     BigDecimal값(null일 수 있음)
     * @return BigDecimal값
     */
    private BigDecimal safeDecimal(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }
}
