package com.jishop.product.repository;

import com.jishop.product.domain.DiscountStatus;
import com.jishop.product.domain.Product;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface ProductRepository extends JpaRepository<Product, Long>, ProductRepositoryQueryDsl {

    @Query("SELECT p FROM Product p WHERE p.status.discountStatus = :status AND p.status.isDiscount = true")
    Page<Product> findDailyDealProducts(@Param("status") DiscountStatus status, Pageable pageable);

    @Modifying
    @Query(value = "UPDATE products SET discount_status = 'NONE', is_discount = false " +
            "WHERE discount_status = 'DAILY_DEAL'", nativeQuery = true)
    int resetPreviousDailyDeals();

    @Modifying
    @Query(value = "UPDATE products p " +
            "JOIN ( SELECT id " +
            "FROM products " +
            "WHERE discount_price < origin_price " +
            "AND sale_status = 'SELLING' " +
            "AND secret = false " +
            "ORDER BY RAND() " +
            "LIMIT 100 ) " +
            "AS selected_products ON p.id = selected_products.id " +
            "SET p.discount_status = 'DAILY_DEAL', p.is_discount = true", nativeQuery = true)
    int updateNewDailyDeals();

    /*
     * 인기 검색어·인기 상품에서 노출할 수 있는 상품 조건
     * 판매 중이고, 비공개가 아니며, 삭제되지 않은 상품만 쓴다.
     * 오늘의 특가·위시리스트 인기순과 같은 기준에 삭제 여부를 더했다.
     * 아래 인기 상품용 쿼리 네 개가 같은 조건을 쓴다.
     */
    String POPULAR_VISIBLE_JPQL = "p.status.saleStatus = com.jishop.product.domain.SaleStatus.SELLING "
            + "AND p.status.secret = false AND p.deleteStatus = false";
    String POPULAR_VISIBLE_SQL = "sale_status = 'SELLING' AND secret = false AND delete_status = false";

    /** 브랜드명이 정확히 같은 노출 가능 상품이 있는지 (인기 상품 브랜드 경로 판단) */
    @Query("SELECT CASE WHEN COUNT(p) > 0 THEN true ELSE false END FROM Product p "
            + "WHERE p.productInfo.brand = :brand AND " + POPULAR_VISIBLE_JPQL)
    boolean existsPopularCandidateByBrand(@Param("brand") String brand);

    /** 브랜드명이 정확히 같은 노출 가능 상품 (인기 상품 브랜드 경로 후보) */
    @Query("SELECT p FROM Product p WHERE p.productInfo.brand = :brand AND " + POPULAR_VISIBLE_JPQL)
    List<Product> findPopularCandidatesByBrand(@Param("brand") String brand);

    // "남성 셔츠" 가 검색어로 들어온 경우 +남성 +셔츠로 변환(BOOLEAN MODE)
    // "남성셔츠" 가 검색으로 들어온 경우 남성, 성셔, 셔츠로 변환(ngram parser)
    /** FULLTEXT로 찾은 노출 가능 상품이 있는지 (검색어 저장 때 관련 상품 확인) */
    @Query(
            value = "SELECT EXISTS (SELECT 1 FROM products WHERE MATCH(name, brand) AGAINST(:keyword IN BOOLEAN MODE) AND "
                    + POPULAR_VISIBLE_SQL + ")",
            nativeQuery = true
    )
    Long existsPopularCandidateByFulltext(@Param("keyword") String keyword);

    /** FULLTEXT로 찾은 노출 가능 상품 (인기 상품 FULLTEXT 경로 후보) */
    @Query(
            value = "SELECT * FROM products WHERE MATCH(name, brand) AGAINST(:keyword IN BOOLEAN MODE) AND "
                    + POPULAR_VISIBLE_SQL,
            nativeQuery = true
    )
    List<Product> findPopularCandidatesByFulltext(@Param("keyword") String keyword);
}
