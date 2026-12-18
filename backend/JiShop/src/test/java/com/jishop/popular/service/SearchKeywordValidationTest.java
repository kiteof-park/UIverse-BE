package com.jishop.popular.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jishop.product.repository.ProductRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * 검색어 저장 서비스의 검증 순서 단위 테스트
 * D8(null 검색어 NPE), D12(검색어 저장 때 관련 상품 확인에 노출 조건), I3(FULLTEXT 입력 처리)
 */
@ExtendWith(MockitoExtension.class)
class SearchKeywordValidationTest {

    @Mock
    private ProductRepository productRepository;
    @Mock
    private RedisTemplate<String, Object> redisTemplate;
    @Mock
    private ZSetOperations<String, Object> zSetOperations;

    private SearchServiceImpl searchService;

    @BeforeEach
    void setUp() {
        searchService = new SearchServiceImpl(productRepository, redisTemplate, new ObjectMapper());
    }

    @ParameterizedTest(name = "[{0}]")
    @NullSource
    @ValueSource(strings = {"", "   "})
    @DisplayName("null·빈 검색어는 전처리 전에 걸러 예외 없이 저장하지 않는다 - D8")
    void invalidKeywordIsRejectedBeforePreprocessing(String keyword) {
        boolean processed = searchService.processSearch(keyword, "127.0.0.1");

        assertThat(processed).isFalse();
        verifyNoInteractions(productRepository, redisTemplate);
    }

    @Test
    @DisplayName("유효한 검색어는 검증 뒤 +를 붙여 노출 가능 상품을 확인하고 저장한다 - D8, D12")
    void validKeywordIsPreprocessedAfterValidation() {
        when(productRepository.existsPopularCandidateByFulltext("+나이키 +에어")).thenReturn(1L);
        when(redisTemplate.opsForZSet()).thenReturn(zSetOperations);

        boolean processed = searchService.processSearch(" 나이키  에어 ", "127.0.0.1");

        assertThat(processed).isTrue();
        verify(zSetOperations).incrementScore(anyString(), eq("+나이키 +에어"), eq(1.0));
    }

    @ParameterizedTest(name = "[{0}]")
    @ValueSource(strings = {"()", "- *", "\""})
    @DisplayName("연산자 문자만 있는 검색어는 상품 확인 없이 저장하지 않는다 - I3")
    void operatorOnlyKeywordIsRejected(String keyword) {
        boolean processed = searchService.processSearch(keyword, "127.0.0.1");

        assertThat(processed).isFalse();
        verifyNoInteractions(productRepository, redisTemplate);
    }

    @Test
    @DisplayName("연산자 문자를 지운 검색어로 상품을 확인하고 저장한다 - I3")
    void operatorCharactersAreRemovedBeforeSaving() {
        when(productRepository.existsPopularCandidateByFulltext("+가방")).thenReturn(1L);
        when(redisTemplate.opsForZSet()).thenReturn(zSetOperations);

        boolean processed = searchService.processSearch("(가방", "127.0.0.1");

        assertThat(processed).isTrue();
        verify(zSetOperations).incrementScore(anyString(), eq("+가방"), eq(1.0));
    }

    @Test
    @DisplayName("노출 가능한 관련 상품이 없으면 저장하지 않는다 - D12")
    void keywordWithoutVisibleProductIsNotSaved() {
        when(productRepository.existsPopularCandidateByFulltext("+숨김상품")).thenReturn(0L);

        boolean processed = searchService.processSearch("숨김상품", "127.0.0.1");

        assertThat(processed).isFalse();
        verifyNoInteractions(redisTemplate);
    }
}
