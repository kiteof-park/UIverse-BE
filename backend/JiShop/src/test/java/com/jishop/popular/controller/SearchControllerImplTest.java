package com.jishop.popular.controller;

import com.jishop.common.exception.ExceptionController;
import com.jishop.popular.service.SearchService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 검색어 저장 API(POST /search) 요청 검증 테스트
 * D8(null 검색어 NPE, 컨트롤러 @Valid 없음)
 */
class SearchControllerImplTest {

    private SearchService searchService;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        searchService = mock(SearchService.class);
        mockMvc = MockMvcBuilders.standaloneSetup(new SearchControllerImpl(searchService))
                .setControllerAdvice(new ExceptionController())
                .build();
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {
            "{\"keyword\": null}",
            "{}",
            "{\"keyword\": \"\"}",
            "{\"keyword\": \"   \"}"
    })
    @DisplayName("null·빈 검색어는 서비스에 닿기 전에 400으로 응답한다 - D8")
    void blankKeywordIsBadRequest(String body) throws Exception {
        mockMvc.perform(post("/search").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(searchService);
    }

    @Test
    @DisplayName("검색어가 있으면 서비스에 넘기고 200으로 응답한다")
    void validKeywordIsOk() throws Exception {
        mockMvc.perform(post("/search").contentType(MediaType.APPLICATION_JSON).content("{\"keyword\": \"나이키\"}"))
                .andExpect(status().isOk());

        verify(searchService).processSearch(eq("나이키"), anyString());
    }
}
