package com.jishop.order.repository;

import com.jishop.order.repository.OrderDetailRepository.ProductOrderCount;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * I1(주문량 집계에 주문 상태 필터 없음), I2(상품마다 따로 하던 주문량 조회를 묶음 조회로 바꿈) 쿼리 테스트
 * 실제 MySQL(test-env.ps1의 Docker jishop_shop)에서 주문량 쿼리 두 개가
 * 결제 완료 이후 상태이고 삭제되지 않은 주문만 세는지 확인한다.
 *
 * 전체 주문량 쿼리는 인기 상품 점수와 오늘의 특가 판매량 표시가 함께 쓴다.
 * 주문마다 수량을 2의 거듭제곱으로 달리 넣어, 합계만 보고 어느 주문을 셌는지 알 수 있게 했다.
 */
@SpringBootTest
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class OrderCountQueryTest {

    private static final long CATEGORY_ID = 990_101L;
    private static final long PRODUCT_ID = 990_101L;
    private static final long SALE_PRODUCT_ID = 990_101L;
    private static final long FIRST_ORDER_ID = 990_101L;
    private static final long LAST_ORDER_ID = 990_120L;
    /** 주문을 넣지 않은 상품 ID(묶음 조회 결과에 없어야 한다) */
    private static final long NO_ORDER_PRODUCT_ID = 990_102L;

    /** 결제 대기 1 */
    private static final int PENDING = 1;
    /** 결제 완료부터 구매 확정까지 7개 상태: 2 + 4 + ... + 128 */
    private static final int PAID_RECENT = 2 + 4 + 8 + 16 + 32 + 64 + 128;
    /** 취소(취소하면 삭제도 된다) 256 */
    private static final int CANCELED = 256;
    /** 결제 완료지만 삭제된 주문 512 */
    private static final int DELETED_PAID = 512;
    /** 2달 전 구매 확정 1024 */
    private static final int PAID_OLD = 1024;

    @Autowired
    private OrderDetailRepository orderDetailRepository;
    @Autowired
    @Qualifier("shopDataSource")
    private DataSource dataSource;

    private JdbcTemplate jdbc;
    private long nextOrderId = FIRST_ORDER_ID;

    @BeforeAll
    void setUp() {
        jdbc = new JdbcTemplate(dataSource);
        deleteTestRows();

        jdbc.update("INSERT INTO category (id, current_id, parent_id, level, name, whole_category_id, whole_category_name, "
                        + "delete_status, created_at, updated_at) VALUES (?, ?, NULL, 1, 'I1 테스트', ?, 'I1 테스트', 0, NOW(), NOW())",
                CATEGORY_ID, CATEGORY_ID, String.valueOf(CATEGORY_ID));
        jdbc.update("INSERT INTO products (id, category_id, l_cat_id, mall_seq, manufacture_date, brand, name, description, "
                        + "main_image, origin_price, discount_price, discount_rate, product_view_count, wish_list_count, "
                        + "sale_status, secret, delete_status, labels, discount_status, is_discount, created_at, updated_at) "
                        + "VALUES (?, ?, ?, 1, NOW(), 'I1브랜드', 'I1 테스트 상품', 'I1 테스트 상품', 'image.png', 10000, 9000, 10, 0, 0, "
                        + "'SELLING', false, false, 'NONE', 'NONE', false, NOW(), NOW())",
                PRODUCT_ID, CATEGORY_ID, CATEGORY_ID);
        jdbc.update("INSERT INTO sales_products (id, product_id, option_id, name, delete_status, created_at, updated_at) "
                + "VALUES (?, ?, NULL, 'I1 테스트 상품', false, NOW(), NOW())", SALE_PRODUCT_ID, PRODUCT_ID);

        LocalDateTime now = LocalDateTime.now();
        insertOrder("PAYMENT_PENDING", false, now, PENDING);
        insertOrder("PAYMENT_COMPLETED", false, now, 2);
        insertOrder("PRODUCT_PREPARING", false, now, 4);
        insertOrder("SHIPMENT_STARTED", false, now, 8);
        insertOrder("SHIPMENT_PROCESSING", false, now, 16);
        insertOrder("DELIVERED", false, now, 32);
        insertOrder("ORDER_COMPLETED", false, now, 64);
        insertOrder("PURCHASED_CONFIRMED", false, now, 128);
        insertOrder("ORDER_CANCELED", true, now, CANCELED);
        insertOrder("PAYMENT_COMPLETED", true, now, DELETED_PAID);
        insertOrder("PURCHASED_CONFIRMED", false, now.minusMonths(2), PAID_OLD);
    }

    @AfterAll
    void tearDown() {
        deleteTestRows();
    }

    @Test
    @DisplayName("최근 주문량은 기간 안의 결제 완료 이후·삭제 안 된 주문만 센다 - I1, I2")
    void recentOrdersCountOnlyPaidOrders() {
        List<ProductOrderCount> counts = orderDetailRepository.countRecentOrdersByProductIds(
                List.of(PRODUCT_ID, NO_ORDER_PRODUCT_ID), LocalDateTime.now().minusMonths(1));

        // 주문이 없는 상품은 결과에 없다(점수 계산에서 0으로 처리)
        assertThat(counts).extracting(ProductOrderCount::getProductId).containsExactly(PRODUCT_ID);
        assertThat(counts).extracting(ProductOrderCount::getOrderCount).containsExactly(PAID_RECENT);
    }

    @Test
    @DisplayName("전체 주문량은 결제 완료 이후·삭제 안 된 주문만 센다 - I1, I2")
    void totalOrdersCountOnlyPaidOrders() {
        List<ProductOrderCount> counts = orderDetailRepository.countTotalOrdersByProductIds(
                List.of(PRODUCT_ID, NO_ORDER_PRODUCT_ID));

        assertThat(counts).extracting(ProductOrderCount::getProductId).containsExactly(PRODUCT_ID);
        assertThat(counts).extracting(ProductOrderCount::getOrderCount).containsExactly(PAID_RECENT + PAID_OLD);
    }

    @Test
    @DisplayName("오늘의 특가 판매량은 상품 하나의 전체 주문량 쿼리를 그대로 쓴다 - I1")
    void dailyDealTotalOrdersCountOnlyPaidOrders() {
        Integer count = orderDetailRepository.countTotalOrdersByProductId(PRODUCT_ID);

        assertThat(count).isEqualTo(PAID_RECENT + PAID_OLD);
    }

    private void insertOrder(String status, boolean deleted, LocalDateTime createdAt, int quantity) {
        long orderId = nextOrderId++;
        jdbc.update("INSERT INTO orders (id, status, user_id, total_order_price, total_discount_price, total_payment_price, "
                        + "recipient, phone, zonecode, address, detail_address, delete_status, created_at, updated_at) "
                        + "VALUES (?, ?, NULL, 10000, 0, 10000, '받는 사람', '010-0000-0000', '00000', '주소', '상세 주소', ?, ?, ?)",
                orderId, status, deleted, createdAt, createdAt);
        // 주문 취소(OrderCancelServiceImpl)는 주문만 삭제 표시하고 주문 상세는 그대로 둔다
        jdbc.update("INSERT INTO order_detail (id, order_id, sale_product_id, quantity, order_price, discount_price, "
                        + "payment_price, discount_value, delete_status, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, 10000, 0, 10000, 0, false, ?, ?)",
                orderId, orderId, SALE_PRODUCT_ID, quantity, createdAt, createdAt);
    }

    private void deleteTestRows() {
        jdbc.update("DELETE FROM order_detail WHERE id BETWEEN ? AND ?", FIRST_ORDER_ID, LAST_ORDER_ID);
        jdbc.update("DELETE FROM orders WHERE id BETWEEN ? AND ?", FIRST_ORDER_ID, LAST_ORDER_ID);
        jdbc.update("DELETE FROM sales_products WHERE id = ?", SALE_PRODUCT_ID);
        jdbc.update("DELETE FROM products WHERE id = ?", PRODUCT_ID);
        jdbc.update("DELETE FROM category WHERE id = ?", CATEGORY_ID);
    }
}
