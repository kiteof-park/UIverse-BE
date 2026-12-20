package com.jishop.popular;

import com.jishop.order.repository.OrderDetailRepository;
import com.jishop.reviewproduct.domain.ReviewProduct;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 리뷰 R1-1 검증 전용: I2 수정 전(f429032) 상품 하나씩 묻던 쿼리를 테스트에서만 재현한다.
 * 운영 코드에서는 지웠다. 새 묶음 쿼리와 값이 같은지 비교하는 데만 쓴다.
 * JPQL과 반환 타입은 수정 전 OrderDetailRepository·ReviewProductRepository와 같다.
 */
public interface LegacyScoreQueryRepository extends Repository<ReviewProduct, Long> {

    @Query("SELECT COALESCE(SUM(od.quantity), 0) FROM OrderDetail od " +
            "JOIN od.saleProduct sp " +
            "JOIN sp.product p " +
            "JOIN od.order o " +
            "WHERE p.id = :productId AND o.createdAt >= :startDate AND " + OrderDetailRepository.SOLD_ORDER_JPQL)
    Integer countRecentOrdersByProductId(@Param("productId") Long productId,
                                         @Param("startDate") LocalDateTime startDate);

    /** 운영 코드의 OrderDetailRepository.countTotalOrdersByProductId(오늘의 특가용)와 같은 쿼리 */
    @Query("SELECT COALESCE(SUM(od.quantity), 0) FROM OrderDetail od " +
            "JOIN od.saleProduct sp " +
            "JOIN sp.product p " +
            "JOIN od.order o " +
            "WHERE p.id = :productId AND " + OrderDetailRepository.SOLD_ORDER_JPQL)
    Integer countTotalOrdersByProductId(@Param("productId") Long productId);

    @Query("SELECT CASE WHEN rp.reviewCount > 0 " +
            "THEN CAST(rp.reviewScore as double) / rp.reviewCount " +
            "ELSE 0 END " +
            "FROM ReviewProduct rp " +
            "WHERE rp.product.id = :productId")
    BigDecimal getReviewRatingByProductId(@Param("productId") Long productId);

    @Query("SELECT COALESCE(rp.reviewCount, 0) FROM ReviewProduct rp " +
            "WHERE rp.product.id = :productId")
    Integer countReviewsByProductId(@Param("productId") Long productId);
}
