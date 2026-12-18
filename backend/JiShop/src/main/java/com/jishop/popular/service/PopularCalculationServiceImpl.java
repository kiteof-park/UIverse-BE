package com.jishop.popular.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jishop.popular.PopularRedisKeys;
import com.jishop.popular.dto.PopularKeywordResponse;
import com.jishop.popular.dto.PopularProductResponse;
import com.jishop.popular.dto.PopularResponse;
import com.jishop.product.domain.Product;
import com.jishop.product.repository.ProductRepository;
import com.jishop.productscore.domain.ProductScore;
import com.jishop.productscore.service.ProductScoreService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.util.*;
import java.util.stream.Collectors;

@Slf4j
@Service
@Transactional
@RequiredArgsConstructor
public class PopularCalculationServiceImpl implements PopularCalculationService {

    private final RedisTemplate<String, Object> redisTemplate;
    private final ProductRepository productRepository;
    private final ProductScoreService productScoreService;
    private final ObjectMapper objectMapper;

    /**
     * Redis에 저장된 인기검색어를 기반으로 각 검색어별 인기 상품을 반환하고, 그 결과를 캐싱
     *
     * @param key   인기검색어 시간대(yyyyMMddHH), 접두어 없는 시간 문자열
     * @return 인기검색어와 인기상품 리스트
     */
    @Override
    public PopularKeywordResponse calculateAndCacheResult(String key) {
        // 계산 시간은 조회 락 대기 시간(PopularServiceImpl.lockWaitTime)을 정하는 근거로 쓴다
        long startedAt = System.nanoTime();

        //  Redis에서 시간대 key로 인기 검색어 상위 10개 가져오기
        String redisKey = PopularRedisKeys.main(key);
        Set<ZSetOperations.TypedTuple<Object>> popularKewords = redisTemplate.opsForZSet()
                .reverseRangeWithScores(redisKey, 0, 9);

        List<PopularResponse> keywords = new ArrayList<>();
        int rank = 1;

        for(ZSetOperations.TypedTuple<Object> keyword : popularKewords) {
            String keywordValue = removePlusSign((String)keyword.getValue());
            keywordValue = keywordValue.replace("\"", "");

            List<PopularProductResponse> popularProducts = findPopularProductsByKeyword(keywordValue, 4);
            keywords.add(new PopularResponse(
                    String.valueOf(rank++),
                    keywordValue,
                    popularProducts));
        }

        PopularKeywordResponse response = new PopularKeywordResponse(
                redisKey.substring(redisKey.length() - 2),
                keywords
        );

        // 캐시에 결과 저장 및 만료 시각 설정
        // 결과는 다음 시간대 내내 제공되므로, 계산 시각과 관계없이 제공 시간대 종료 + 여유 시간에 만료
        String resultKey = PopularRedisKeys.result(key);

        // JSON 역직렬화 오류로 String으로 Redis에 저장
        try{
            String stringResponse = objectMapper.writeValueAsString(response);
            redisTemplate.opsForValue().set(resultKey, stringResponse);
            redisTemplate.expireAt(resultKey, PopularRedisKeys.resultExpireAt(key));
        } catch(JsonProcessingException e) {
            log.error("인기 검색어 결과 JSON 직렬화 실패", e);
        }
        log.info("인기 검색어 계산 완료 : {}, 검색어 {}개, {}ms",
                key, keywords.size(), Duration.ofNanos(System.nanoTime() - startedAt).toMillis());
        return response;
    }

    /**
     * 검색 키워드로 검색한 상품 목록 중 점수를 기준으로 상위 4(limit)개 인기상품 반환
     * 검색 키워드는 브랜드명을 우선순위로 두고 처리
     * 상품 점수가 0인 경우 상품 조회수를 기준으로 인기상품 반환
     *
     * @param keyword   검색 키워드
     * @param limit     반환할 상품 목록 개수
     * @return 상품 리스트
     */
    @Override
    public List<PopularProductResponse> findPopularProductsByKeyword(String keyword, int limit) {
        // 브랜드명 비교에는 원래 검색어를 쓴다
        // "+" 변환은 FULLTEXT BOOLEAN MODE 전용이라 FULLTEXT 호출 직전에만 한다
        String brand = keyword.trim();
        List<Product> products;

        // 브랜드 이름과 정확히 일치하는 경우
        // 후보 조회는 판매 중·공개·삭제 안 된 상품만 쓴다(ProductRepository.POPULAR_VISIBLE_*)
        if(productRepository.existsPopularCandidateByBrand(brand)){
            products = productRepository.findPopularCandidatesByBrand(brand);
        }
        // 그 외에는 Fulltext 검색으로 통합 처리
        else {
            products = productRepository.findPopularCandidatesByFulltext(convertToBooleanString(keyword));
        }

        // 상품 리스트를 ProductScoreService로 전달해 상품들의 점수를 계산
        List<ProductScore> productScores = productScoreService.calculateAndUpdateScore(products);
    
        // 모든 상품 리스트의 점수가 0점인지 확인
        // 점수는 계산으로 만든 새 객체라 == 로는 비교할 수 없어 값(signum)으로 확인한다
        boolean allZeroScore =  productScores.stream()
                .allMatch(score -> score.getWeightedScore().signum() == 0);
        
        // 모든 상품 리스트의 점수가 0점이면 상품 조회수(product_view_count)를 기준으로 정렬
        if(allZeroScore){
            return products.stream()
                    .sorted(Comparator.comparing(Product::getProductViewCount).reversed())
                    .limit(limit)
                    .map(this::convertToPopularProductResponseFromProduct)
                    .toList();
        }
        
        else{
            return productScores.stream()
                    .sorted(Comparator.comparing(ProductScore::getWeightedScore).reversed())
                    .limit(limit)
                    .map(this::convertToPopularProductResponse)
                    .toList();
        }
    }

    /**
     * 상품 점수 정보를 기반으로 인기 상품 DTO로 변환
     *
     * @param productScore  상품 점수
     * @return 인기 상품 DTO
     */
    @Override
    public PopularProductResponse convertToPopularProductResponse(ProductScore productScore){
        Product product = productScore.getProduct();
        return new PopularProductResponse(
                product.getId(),
                product.getImage().getMainImage(),
                product.getProductInfo().getBrand(),
                product.getProductInfo().getName(),
                product.getProductInfo().getOriginPrice(),
                product.getProductInfo().getDiscountPrice(),
                productScore.getProduct().getProductInfo().getDiscountRate(),
                productScore.getTotalOrderCount(),
                productScore.getReviewRating().doubleValue()
        );
    }

    /**
     * 상품 조회수를 기반으로 인기상품 DTO 반환
     * 
     * @param product   상품
     * @return 인기상품 DTO
     */
    public PopularProductResponse convertToPopularProductResponseFromProduct(Product product){
        return new PopularProductResponse(
                product.getId(),
                product.getImage().getMainImage(),
                product.getProductInfo().getBrand(),
                product.getProductInfo().getName(),
                product.getProductInfo().getOriginPrice(),
                product.getProductInfo().getDiscountPrice(),
                product.getProductInfo().getDiscountRate(),
                0,
                0.0
        );
    }

    /**
     * 검색어 전처리 메서드
     * 검색어로 상품 리스트 조회 시 fulltext index를 boolean mode로 사용하기 위함
     *
     * @param keyword   입력받은 검색어
     * @return          전처리된 검색어
     */
    private String convertToBooleanString(String keyword){
        return Arrays.stream(keyword.trim().split("\\s+"))
                .filter(word -> !word.isBlank())
                .map(word -> "+" + word)
                .collect(Collectors.joining(" "));
    }

    /**
     * 검색어 결과 전처리 메서드
     *
     * @param keyword   DB 조회 시 BOOLEAN MODE로 전처리된 검색어
     * @return          + 문자가 빠진 검색어
     */
    private String removePlusSign(String keyword){
        return keyword.replace("+", "");
    }
}
