package com.jishop.order.repository;

import com.jishop.order.domain.OrderDetail;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface OrderDetailRepository extends JpaRepository<OrderDetail, Long> {

    /**
     * 판매로 세는 주문 조건 (주문 별칭 o)
     * 결제 완료 이후 상태이고 삭제되지 않은 주문만 센다.
     * 결제 대기·취소 주문은 빠진다.
     * 셀 상태를 나열해, 나중에 반품 같은 상태가 생겨도 이 목록을 고치기 전에는 세지 않는다.
     */
    String SOLD_ORDER_JPQL = "o.status IN ("
            + "com.jishop.order.domain.OrderStatus.PAYMENT_COMPLETED, "
            + "com.jishop.order.domain.OrderStatus.PRODUCT_PREPARING, "
            + "com.jishop.order.domain.OrderStatus.SHIPMENT_STARTED, "
            + "com.jishop.order.domain.OrderStatus.SHIPMENT_PROCESSING, "
            + "com.jishop.order.domain.OrderStatus.DELIVERED, "
            + "com.jishop.order.domain.OrderStatus.ORDER_COMPLETED, "
            + "com.jishop.order.domain.OrderStatus.PURCHASED_CONFIRMED) "
            + "AND o.deleteStatus = false";

    @Query("select od from OrderDetail od " +
            "join fetch od.saleProduct sp " +
            "left join fetch sp.option o " +
            "join fetch sp.product p " +
            "where od.id = :orderDetailId")
    Optional<OrderDetail> findOrderDetailForReviewById(@Param("orderDetailId") Long orderDetailId);

    /**
     * 최근 1달 동안 상품(product) 주문량 조회
     * 판매로 세는 주문(SOLD_ORDER_JPQL)만 센다.
     *
     * @param productId     조회할 상품id
     * @param startDate     조회 시작 날짜(1달전 )
     * @return 주문량 합계
     */
    @Query("SELECT COALESCE(SUM(od.quantity), 0) FROM OrderDetail od " +
            "JOIN od.saleProduct sp " +
            "JOIN sp.product p " +
            "JOIN od.order o " +
            "WHERE p.id = :productId AND o.createdAt >= :startDate AND " + SOLD_ORDER_JPQL)
    Integer countRecentOrdersByProductId(@Param("productId") Long productId,
                                     @Param("startDate") LocalDateTime startDate);

    /**
     * 여러 상품(product)의 최근 주문량을 한 번에 조회 (인기 상품 점수)
     * 판매로 세는 주문(SOLD_ORDER_JPQL)만 센다.
     * 기간 안에 팔린 주문이 없는 상품은 결과에 없다.
     *
     * @param productIds    조회할 상품id 목록
     * @param startDate     조회 시작 날짜(1달전)
     * @return 상품별 주문량 합계
     */
    @Query("SELECT p.id AS productId, SUM(od.quantity) AS orderCount FROM OrderDetail od " +
            "JOIN od.saleProduct sp " +
            "JOIN sp.product p " +
            "JOIN od.order o " +
            "WHERE p.id IN :productIds AND o.createdAt >= :startDate AND " + SOLD_ORDER_JPQL + " " +
            "GROUP BY p.id")
    List<ProductOrderCount> countRecentOrdersByProductIds(@Param("productIds") Collection<Long> productIds,
                                                          @Param("startDate") LocalDateTime startDate);

    /**
     * 여러 상품(product)의 전체 주문량을 한 번에 조회 (인기 상품 점수)
     * 판매로 세는 주문(SOLD_ORDER_JPQL)만 센다.
     * 팔린 주문이 없는 상품은 결과에 없다.
     *
     * @param productIds    조회할 상품id 목록
     * @return 상품별 주문량 합계
     */
    @Query("SELECT p.id AS productId, SUM(od.quantity) AS orderCount FROM OrderDetail od " +
            "JOIN od.saleProduct sp " +
            "JOIN sp.product p " +
            "JOIN od.order o " +
            "WHERE p.id IN :productIds AND " + SOLD_ORDER_JPQL + " " +
            "GROUP BY p.id")
    List<ProductOrderCount> countTotalOrdersByProductIds(@Param("productIds") Collection<Long> productIds);

    /** 상품별 주문량 합계 */
    interface ProductOrderCount {
        Long getProductId();
        Integer getOrderCount();
    }

    /**
     * 특정 상품(product)의 주문량 조회
     * 판매로 세는 주문(SOLD_ORDER_JPQL)만 센다.
     * 인기 상품 점수와 오늘의 특가 판매량 표시가 함께 쓴다.
     *
     * @param productId     조회할 상품id
     * @return 주문량 합계
     */
    @Query("SELECT COALESCE(SUM(od.quantity), 0) FROM OrderDetail od " +
            "JOIN od.saleProduct sp " +
            "JOIN sp.product p " +
            "JOIN od.order o " +
            "WHERE p.id = :productId AND " + SOLD_ORDER_JPQL)
    Integer countTotalOrdersByProductId(@Param("productId") Long productId);
}