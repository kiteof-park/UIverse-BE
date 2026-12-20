package com.jishop.productscore.dto;

import com.jishop.product.domain.Product;

import java.math.BigDecimal;

/**
 * 상품 하나의 점수 계산 결과
 * DB에 저장하지 않는다. 인기 상품을 고르는 동안에만 쓰고 버린다.
 * (저장하던 ProductScore 엔티티와 구분하려고 따로 둔다)
 *
 * @param product           점수를 계산한 상품
 * @param recentOrderCount  최근 1달 주문량
 * @param reviewRating      리뷰 평점
 * @param reviewCount       리뷰 수
 * @param totalOrderCount   전체 주문량
 * @param recentOrderScore  최근 1달 주문량 정규화 점수(0~10)
 * @param reviewRatingScore 리뷰 평점 정규화 점수(0~10)
 * @param reviewCountScore  리뷰 수 정규화 점수(0~10)
 * @param totalOrderScore   전체 주문량 정규화 점수(0~10)
 * @param weightedScore     가중치를 적용한 최종 점수
 */
public record ProductScoreResult(
        Product product,
        int recentOrderCount,
        BigDecimal reviewRating,
        int reviewCount,
        int totalOrderCount,
        BigDecimal recentOrderScore,
        BigDecimal reviewRatingScore,
        BigDecimal reviewCountScore,
        BigDecimal totalOrderScore,
        BigDecimal weightedScore
) {
}
