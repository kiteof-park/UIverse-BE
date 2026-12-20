package com.jishop.popular;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.jishop.popular.dto.PopularProductResponse;
import com.jishop.popular.service.PopularCalculationService;
import com.jishop.product.domain.Product;
import com.jishop.product.repository.ProductRepository;
import com.jishop.productscore.dto.ProductScoreResult;
import com.jishop.productscore.service.ProductScoreService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * I2(GET 요청의 조회 비용과 쓰기 작업) 실제 MySQL 테스트
 * 실제 MySQL(test-env.ps1의 Docker jishop_shop)에서 인기 상품을 고를 때
 * 점수 순위가 그대로인지, 후보 상품 수와 관계없이 SQL 수가 같은지, product_scores를 건드리지 않는지 확인한다.
 *
 * 순위 기대값은 점수 공식(가중치 40·25·20·15%, 정규화 상한 50·50·100)으로 계산했다.
 * 브랜드 경로를 써서 FULLTEXT 인덱스 없이 후보를 고른다.
 */
@SpringBootTest
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PopularScoreQueryTest {

    private static final long CATEGORY_ID = 990_201L;
    private static final long FIRST_ID = 990_201L;
    private static final long LAST_ID = 990_230L;

    /** 후보 상품이 1개인 브랜드 */
    private static final String SINGLE_BRAND = "I2한개브랜드";
    private static final long SINGLE = 990_201L;

    /** 후보 상품이 3개인 브랜드 */
    private static final String TRIPLE_BRAND = "I2세개브랜드";
    /** 최근 주문 20, 리뷰 2개(점수 합 9, 평점 4.5) → 4.0×0.40 + 9.0×0.25 + 0.4×0.20 + 2.0×0.15 = 4.23 */
    private static final long RECENT_SELLER = 990_202L;
    /** 2달 전 주문 100, 리뷰 3개(점수 합 13) → 0 + 8.666…×0.25 + 0.6×0.20 + 10.0×0.15 ≈ 3.79 */
    private static final long OLD_SELLER = 990_203L;
    /** 주문·리뷰 없음 → 0 */
    private static final long NO_SALES = 990_204L;

    /** 수정 전·후 값 비교용 브랜드(위 순위·SQL 수 테스트에 섞이지 않게 따로 둔다) */
    private static final String COMPARE_BRAND = "I2비교브랜드";
    /** review_products 행은 있지만 리뷰 수 0 → 평점 CASE의 ELSE 0 */
    private static final long ZERO_REVIEW = 990_205L;
    /** 리뷰 7개, 점수 합 10 → 평점 10/7 = 1.428571…(순환소수) */
    private static final long REPEATING_RATING = 990_206L;

    @Autowired
    private PopularCalculationService popularCalculationService;
    @Autowired
    private ProductRepository productRepository;
    @Autowired
    private ProductScoreService productScoreService;
    @Autowired
    private LegacyScoreQueryRepository legacyScoreQueryRepository;
    @Autowired
    @Qualifier("shopDataSource")
    private DataSource dataSource;

    private JdbcTemplate jdbc;
    private long nextOrderId = FIRST_ID;

    @BeforeAll
    void setUp() {
        jdbc = new JdbcTemplate(dataSource);
        deleteTestRows();

        jdbc.update("INSERT INTO category (id, current_id, parent_id, level, name, whole_category_id, whole_category_name, "
                        + "delete_status, created_at, updated_at) VALUES (?, ?, NULL, 1, 'I2 테스트', ?, 'I2 테스트', 0, NOW(), NOW())",
                CATEGORY_ID, CATEGORY_ID, String.valueOf(CATEGORY_ID));
        insertProduct(SINGLE, SINGLE_BRAND);
        insertProduct(RECENT_SELLER, TRIPLE_BRAND);
        insertProduct(OLD_SELLER, TRIPLE_BRAND);
        insertProduct(NO_SALES, TRIPLE_BRAND);
        insertProduct(ZERO_REVIEW, COMPARE_BRAND);
        insertProduct(REPEATING_RATING, COMPARE_BRAND);

        LocalDateTime now = LocalDateTime.now();
        insertOrder(SINGLE, "PAYMENT_COMPLETED", false, now, 5);
        insertOrder(RECENT_SELLER, "PAYMENT_COMPLETED", false, now, 20);
        // 취소·삭제 주문은 판매로 세지 않는다(I1). 세면 RECENT_SELLER 주문량이 70이 된다
        insertOrder(RECENT_SELLER, "ORDER_CANCELED", true, now, 50);
        insertOrder(OLD_SELLER, "PURCHASED_CONFIRMED", false, now.minusMonths(2), 100);
        insertOrder(REPEATING_RATING, "DELIVERED", false, now, 37);
        insertOrder(REPEATING_RATING, "PURCHASED_CONFIRMED", false, now.minusMonths(3), 64);

        insertReviewProduct(SINGLE, 1, 5);
        insertReviewProduct(RECENT_SELLER, 2, 9);
        insertReviewProduct(OLD_SELLER, 3, 13);
        insertReviewProduct(ZERO_REVIEW, 0, 0);
        insertReviewProduct(REPEATING_RATING, 7, 10);
    }

    @AfterAll
    void tearDown() {
        deleteTestRows();
    }

    @Test
    @DisplayName("점수 순으로 고르고, 응답의 주문량·평점은 점수 계산에 쓴 값이다 - I2")
    void selectsByWeightedScore() {
        List<PopularProductResponse> result = popularCalculationService.findPopularProductsByKeyword(TRIPLE_BRAND, 4);

        assertThat(result).extracting(PopularProductResponse::productId)
                .containsExactly(RECENT_SELLER, OLD_SELLER, NO_SALES);
        assertThat(result).extracting(PopularProductResponse::salesVolume)
                .containsExactly(20, 100, 0);
        // 평점은 리뷰 점수 합 ÷ 리뷰 수를 double로 계산한 값이다
        assertThat(result).extracting(PopularProductResponse::reviewRating)
                .containsExactly(4.5, 13.0 / 3, 0.0);
    }

    @Test
    @DisplayName("후보 상품이 1개든 3개든 SQL 수가 같고, product_scores를 조회·저장하지 않는다 - I2")
    void queryCountDoesNotGrowWithCandidates() {
        List<String> singleSql = captureSql(() -> popularCalculationService.findPopularProductsByKeyword(SINGLE_BRAND, 4));
        List<String> tripleSql = captureSql(() -> popularCalculationService.findPopularProductsByKeyword(TRIPLE_BRAND, 4));

        assertThat(tripleSql).hasSameSizeAs(singleSql);
        // 브랜드 존재 확인 1 + 후보 조회 1 + 최근 주문량 1 + 전체 주문량 1 + 리뷰 1
        assertThat(tripleSql).hasSize(5);
        assertThat(singleSql).noneMatch(sql -> sql.contains("product_scores"));
        assertThat(tripleSql).noneMatch(sql -> sql.contains("product_scores"));
    }

    @Test
    @DisplayName("다른 기능이 상품을 불러올 때도 product_scores를 조회하지 않는다 - I2")
    void loadingProductsDoesNotQueryScores() {
        // 상품 상세(ProductServiceImpl)는 findById, 최근 본 상품·위시리스트는 findAllById로 상품을 불러온다
        List<String> detailSql = captureSql(() -> productRepository.findById(RECENT_SELLER));
        List<String> listSql = captureSql(() -> productRepository.findAllById(List.of(RECENT_SELLER, OLD_SELLER, NO_SALES)));

        assertThat(detailSql).hasSize(1).noneMatch(sql -> sql.contains("product_scores"));
        assertThat(listSql).hasSize(1).noneMatch(sql -> sql.contains("product_scores"));
    }

    @Test
    @DisplayName("수정 전 단건 쿼리와 새 묶음 쿼리의 지표·최종 점수가 BigDecimal 값과 자릿수까지 같다 - I2, 리뷰 R1-1")
    void batchScoresMatchLegacySingleQueries() {
        List<Long> ids = List.of(SINGLE, RECENT_SELLER, OLD_SELLER, NO_SALES, ZERO_REVIEW, REPEATING_RATING);
        Map<Long, Product> productsById = productRepository.findAllById(ids).stream()
                .collect(Collectors.toMap(Product::getId, Function.identity()));
        List<Product> products = ids.stream().map(productsById::get).toList();

        List<ProductScoreResult> scores = productScoreService.calculateScores(products);

        assertThat(scores).hasSize(ids.size());
        LocalDateTime oneMonthAgo = LocalDateTime.now().minusMonths(1);
        for (ProductScoreResult score : scores) {
            Long id = score.product().getId();
            // 수정 전 ProductScoreServiceImpl.calculateScore가 상품마다 보내던 쿼리 4개
            int recent = safeInt(legacyScoreQueryRepository.countRecentOrdersByProductId(id, oneMonthAgo));
            BigDecimal rating = safeDecimal(legacyScoreQueryRepository.getReviewRatingByProductId(id));
            int reviewCount = safeInt(legacyScoreQueryRepository.countReviewsByProductId(id));
            int total = safeInt(legacyScoreQueryRepository.countTotalOrdersByProductId(id));

            assertThat(score.recentOrderCount()).as("최근 주문량, 상품 %d", id).isEqualTo(recent);
            assertThat(score.totalOrderCount()).as("전체 주문량, 상품 %d", id).isEqualTo(total);
            assertThat(score.reviewCount()).as("리뷰 수, 상품 %d", id).isEqualTo(reviewCount);
            // equals는 값과 자릿수(scale)를 모두 비교한다
            assertThat(score.reviewRating()).as("평점, 상품 %d", id).isEqualTo(rating);
            assertThat(score.weightedScore()).as("최종 점수, 상품 %d", id)
                    .isEqualTo(legacyWeightedScore(recent, rating, reviewCount, total));
        }
    }

    /**
     * 수정 전 ProductScoreServiceImpl.calculateScore의 정규화·가중치 식을 그대로 옮겼다(f429032).
     * 수정 후 코드와 독립된 기대값으로 쓴다.
     */
    private static BigDecimal legacyWeightedScore(int recent, BigDecimal rating, int reviewCount, int total) {
        BigDecimal recentOrderScore = legacyNormalize(recent, 50);
        BigDecimal reviewRatingScore = rating.multiply(BigDecimal.valueOf(2));
        BigDecimal reviewCountScore = legacyNormalize(reviewCount, 50);
        BigDecimal totalOrderScore = legacyNormalize(total, 100);
        return recentOrderScore.multiply(new BigDecimal("0.40"))
                .add(reviewRatingScore.multiply(new BigDecimal("0.25")))
                .add(reviewCountScore.multiply(new BigDecimal("0.20")))
                .add(totalOrderScore.multiply(new BigDecimal("0.15")));
    }

    private static BigDecimal legacyNormalize(int value, int maxValue) {
        return BigDecimal.valueOf(Math.min(value, maxValue) * 10.0 / maxValue)
                .setScale(1, RoundingMode.HALF_UP);
    }

    private static int safeInt(Integer value) {
        return value == null ? 0 : value;
    }

    private static BigDecimal safeDecimal(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }

    /** 이 테스트 스레드에서 Hibernate가 보낸 SQL을 모은다(스케줄러 스레드의 SQL은 뺀다) */
    private List<String> captureSql(Runnable action) {
        Logger sqlLogger = (Logger) LoggerFactory.getLogger("org.hibernate.SQL");
        Level previousLevel = sqlLogger.getLevel();
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        sqlLogger.addAppender(appender);
        sqlLogger.setLevel(Level.DEBUG);
        try {
            action.run();
        } finally {
            sqlLogger.setLevel(previousLevel);
            sqlLogger.detachAppender(appender);
        }
        String thread = Thread.currentThread().getName();
        return appender.list.stream()
                .filter(event -> event.getThreadName().equals(thread))
                .map(ILoggingEvent::getFormattedMessage)
                .toList();
    }

    private void insertProduct(long productId, String brand) {
        jdbc.update("INSERT INTO products (id, category_id, l_cat_id, mall_seq, manufacture_date, brand, name, description, "
                        + "main_image, origin_price, discount_price, discount_rate, product_view_count, wish_list_count, "
                        + "sale_status, secret, delete_status, labels, discount_status, is_discount, created_at, updated_at) "
                        + "VALUES (?, ?, ?, 1, NOW(), ?, 'I2 테스트 상품', 'I2 테스트 상품', 'image.png', 10000, 9000, 10, 0, 0, "
                        + "'SELLING', false, false, 'NONE', 'NONE', false, NOW(), NOW())",
                productId, CATEGORY_ID, CATEGORY_ID, brand);
        // 판매 상품 ID는 상품 ID와 같게 둔다
        jdbc.update("INSERT INTO sales_products (id, product_id, option_id, name, delete_status, created_at, updated_at) "
                + "VALUES (?, ?, NULL, 'I2 테스트 상품', false, NOW(), NOW())", productId, productId);
    }

    private void insertOrder(long productId, String status, boolean deleted, LocalDateTime createdAt, int quantity) {
        long orderId = nextOrderId++;
        jdbc.update("INSERT INTO orders (id, status, user_id, total_order_price, total_discount_price, total_payment_price, "
                        + "recipient, phone, zonecode, address, detail_address, delete_status, created_at, updated_at) "
                        + "VALUES (?, ?, NULL, 10000, 0, 10000, '받는 사람', '010-0000-0000', '00000', '주소', '상세 주소', ?, ?, ?)",
                orderId, status, deleted, createdAt, createdAt);
        jdbc.update("INSERT INTO order_detail (id, order_id, sale_product_id, quantity, order_price, discount_price, "
                        + "payment_price, discount_value, delete_status, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, 10000, 0, 10000, 0, false, ?, ?)",
                orderId, orderId, productId, quantity, createdAt, createdAt);
    }

    private void insertReviewProduct(long productId, int reviewCount, int reviewScore) {
        jdbc.update("INSERT INTO review_products (id, product_id, review_count, review_score, delete_status, created_at, updated_at) "
                + "VALUES (?, ?, ?, ?, false, NOW(), NOW())", productId, productId, reviewCount, reviewScore);
    }

    private void deleteTestRows() {
        // 수정 전 코드는 점수를 저장하므로 product_scores도 지운다
        jdbc.update("DELETE FROM product_scores WHERE product_id BETWEEN ? AND ?", FIRST_ID, LAST_ID);
        jdbc.update("DELETE FROM review_products WHERE id BETWEEN ? AND ?", FIRST_ID, LAST_ID);
        jdbc.update("DELETE FROM order_detail WHERE id BETWEEN ? AND ?", FIRST_ID, LAST_ID);
        jdbc.update("DELETE FROM orders WHERE id BETWEEN ? AND ?", FIRST_ID, LAST_ID);
        jdbc.update("DELETE FROM sales_products WHERE id BETWEEN ? AND ?", FIRST_ID, LAST_ID);
        jdbc.update("DELETE FROM products WHERE id BETWEEN ? AND ?", FIRST_ID, LAST_ID);
        jdbc.update("DELETE FROM category WHERE id = ?", CATEGORY_ID);
    }
}
