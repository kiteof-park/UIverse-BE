package com.jishop.popular;

import com.jishop.product.domain.Product;
import com.jishop.product.repository.ProductRepository;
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
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * D12(인기 상품 후보에 노출 필터 없음), I3(FULLTEXT 입력 처리) 쿼리 테스트
 * 실제 MySQL(test-env.ps1의 Docker jishop_shop)에서 인기 상품용 쿼리 네 개가
 * 판매 중·공개·삭제 안 된 상품만 돌려주는지 확인한다.
 * 검색어 변환(FulltextKeyword) 결과가 실제 FULLTEXT에서 어떻게 검색되는지도 확인한다.
 *
 * FULLTEXT(ngram) 인덱스는 저장소의 스키마에 없다.
 * (name, brand) 인덱스가 없으면 테스트가 만들고 끝나면 지운다(prepareFulltextIndex).
 * InnoDB FULLTEXT는 커밋된 행만 검색하므로 데이터는 트랜잭션 없이 넣고 끝나면 지운다.
 */
@SpringBootTest
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PopularCandidateQueryTest {

    private static final String FULLTEXT_INDEX = "ft_products_name_brand_d12_test";
    private static final long CATEGORY_ID = 990_001L;
    private static final long FIRST_PRODUCT_ID = 990_001L;
    private static final long LAST_PRODUCT_ID = 990_010L;

    /** 다른 데이터와 겹치지 않는 브랜드명 */
    private static final String BRAND = "제트큐브랜드";
    /** 비공개 상품만 있는 브랜드 */
    private static final String HIDDEN_ONLY_BRAND = "제트큐숨김";
    /** I3 확인용 상품의 브랜드 */
    private static final String OTHER_BRAND = "큐잼브랜드";

    @Autowired
    private ProductRepository productRepository;
    @Autowired
    @Qualifier("shopDataSource")
    private DataSource dataSource;

    private JdbcTemplate jdbc;
    private boolean createdIndex;

    @BeforeAll
    void setUp() {
        jdbc = new JdbcTemplate(dataSource);
        deleteTestRows();

        prepareFulltextIndex();

        jdbc.update("INSERT INTO category (id, current_id, parent_id, level, name, whole_category_id, whole_category_name, "
                        + "delete_status, created_at, updated_at) VALUES (?, ?, NULL, 1, 'D12 테스트', ?, 'D12 테스트', 0, NOW(), NOW())",
                CATEGORY_ID, CATEGORY_ID, String.valueOf(CATEGORY_ID));

        // 같은 브랜드·같은 키워드에 노출 상태만 다른 상품
        insertProduct(990_001L, BRAND, "제트큐 가방 판매중", "SELLING", false, false);
        insertProduct(990_002L, BRAND, "제트큐 가방 비공개", "SELLING", true, false);
        insertProduct(990_003L, BRAND, "제트큐 가방 삭제", "SELLING", false, true);
        insertProduct(990_004L, BRAND, "제트큐 가방 품절", "SOLD_OUT", false, false);
        insertProduct(990_005L, BRAND, "제트큐 가방 판매중지", "DISCONTINUED", false, false);
        insertProduct(990_006L, BRAND, "제트큐 가방 예약", "RESERVED", false, false);
        // 비공개 상품만 있는 브랜드, 그 상품에만 맞는 키워드
        insertProduct(990_007L, HIDDEN_ONLY_BRAND, "큐브숨김 상품", "SELLING", true, false);
        // I3: 연산자 문자가 들어간 상품명, 1글자로 찾을 상품명
        insertProduct(990_008L, OTHER_BRAND, "C++ 큐잼입문서", "SELLING", false, false);
        insertProduct(990_009L, OTHER_BRAND, "옷걸이 큐잼세트", "SELLING", false, false);
    }

    @AfterAll
    void tearDown() {
        deleteTestRows();
        if (createdIndex) {
            jdbc.execute("ALTER TABLE products DROP INDEX " + FULLTEXT_INDEX);
        }
    }

    @Test
    @DisplayName("브랜드 후보는 판매 중·공개·삭제 안 된 상품만 돌려준다 - D12")
    void brandCandidatesExcludeHiddenProducts() {
        List<Product> products = productRepository.findPopularCandidatesByBrand(BRAND);

        assertThat(products).extracting(Product::getId).containsExactly(990_001L);
    }

    @Test
    @DisplayName("비공개 상품만 있는 브랜드는 브랜드 경로로 판단하지 않는다 - D12")
    void brandExistsIgnoresHiddenOnlyBrand() {
        assertThat(productRepository.existsPopularCandidateByBrand(BRAND)).isTrue();
        assertThat(productRepository.existsPopularCandidateByBrand(HIDDEN_ONLY_BRAND)).isFalse();
    }

    @Test
    @DisplayName("FULLTEXT 후보는 판매 중·공개·삭제 안 된 상품만 돌려준다 - D12")
    void fulltextCandidatesExcludeHiddenProducts() {
        List<Product> products = productRepository.findPopularCandidatesByFulltext("+제트큐");

        assertThat(products).extracting(Product::getId).containsExactly(990_001L);
    }

    @Test
    @DisplayName("검색어 저장 때 관련 상품 확인도 노출 가능한 상품만 센다 - D12")
    void fulltextExistsIgnoresHiddenOnlyKeyword() {
        assertThat(productRepository.existsPopularCandidateByFulltext("+제트큐")).isEqualTo(1L);
        assertThat(productRepository.existsPopularCandidateByFulltext("+큐브숨김")).isEqualTo(0L);
    }

    @Test
    @DisplayName("괄호가 붙은 검색어도 연산자 문자를 지우면 상품을 찾는다 - I3")
    void parenthesisKeywordFindsProductAfterConversion() {
        // 변경 전 변환 결과: 괄호가 연산자로 읽혀 오류 없이 결과가 0개다
        assertThat(productRepository.existsPopularCandidateByFulltext("+(제트큐")).isEqualTo(0L);

        String keyword = FulltextKeyword.toBooleanMode("(제트큐");

        assertThat(keyword).isEqualTo("+제트큐");
        assertThat(productRepository.findPopularCandidatesByFulltext(keyword))
                .extracting(Product::getId).containsExactly(990_001L);
    }

    @Test
    @DisplayName("1글자로 줄어드는 검색어는 찾지 못한다(ngram_token_size 2 한계) - I3")
    void singleCharacterKeywordIsNotFound() {
        // 같은 상품을 2글자 이상 단어로는 찾는다
        assertThat(productRepository.existsPopularCandidateByFulltext(FulltextKeyword.toBooleanMode("큐잼입문서"))).isEqualTo(1L);
        assertThat(productRepository.existsPopularCandidateByFulltext(FulltextKeyword.toBooleanMode("옷걸이"))).isEqualTo(1L);

        // C++는 C 1글자가 되고, 옷은 처음부터 1글자다
        assertThat(productRepository.existsPopularCandidateByFulltext(FulltextKeyword.toBooleanMode("C++"))).isEqualTo(0L);
        assertThat(productRepository.existsPopularCandidateByFulltext(FulltextKeyword.toBooleanMode("옷"))).isEqualTo(0L);
    }

    /**
     * MATCH(name, brand)에 쓸 FULLTEXT 인덱스를 준비한다.
     * InnoDB는 MATCH의 컬럼 목록과 인덱스 컬럼 목록이 정확히 같아야 하므로, 컬럼 구성이 (name, brand)인 인덱스만 찾는다.
     * 그런 인덱스가 있으면 ngram 파서인지 확인해 그대로 쓰고, 없으면 테스트 전용 인덱스를 만든다.
     */
    private void prepareFulltextIndex() {
        List<String> nameBrandIndexes = jdbc.queryForList(
                "SELECT INDEX_NAME FROM information_schema.STATISTICS "
                        + "WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'products' AND INDEX_TYPE = 'FULLTEXT' "
                        + "GROUP BY INDEX_NAME "
                        + "HAVING GROUP_CONCAT(COLUMN_NAME ORDER BY SEQ_IN_INDEX) = 'name,brand'",
                String.class);

        if (nameBrandIndexes.isEmpty()) {
            jdbc.execute("ALTER TABLE products ADD FULLTEXT INDEX " + FULLTEXT_INDEX + " (name, brand) WITH PARSER ngram");
            createdIndex = true;
            return;
        }

        // 운영과 같은 ngram 파서여야 한국어 검색어가 맞게 나뉜다
        String createTable = jdbc.queryForObject("SHOW CREATE TABLE products", (rs, rowNum) -> rs.getString(2));
        String indexName = nameBrandIndexes.get(0);
        boolean ngram = createTable.lines()
                .anyMatch(line -> line.contains("`" + indexName + "`") && line.contains("ngram"));
        assertThat(ngram)
                .as("products의 (name, brand) FULLTEXT 인덱스 %s가 ngram 파서가 아니다. 테스트 DB의 인덱스를 확인한다", indexName)
                .isTrue();
    }

    private void insertProduct(long id, String brand, String name, String saleStatus, boolean secret, boolean deleted) {
        jdbc.update("INSERT INTO products (id, category_id, l_cat_id, mall_seq, manufacture_date, brand, name, description, "
                        + "main_image, origin_price, discount_price, discount_rate, product_view_count, wish_list_count, "
                        + "sale_status, secret, delete_status, labels, discount_status, is_discount, created_at, updated_at) "
                        + "VALUES (?, ?, ?, 1, NOW(), ?, ?, 'D12 테스트 상품', 'image.png', 10000, 9000, 10, 0, 0, "
                        + "?, ?, ?, 'NONE', 'NONE', false, NOW(), NOW())",
                id, CATEGORY_ID, CATEGORY_ID, brand, name, saleStatus, secret, deleted);
    }

    private void deleteTestRows() {
        jdbc.update("DELETE FROM products WHERE id BETWEEN ? AND ?", FIRST_PRODUCT_ID, LAST_PRODUCT_ID);
        jdbc.update("DELETE FROM category WHERE id = ?", CATEGORY_ID);
    }
}
