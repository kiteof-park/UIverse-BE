package com.jishop.popular;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * I3(FULLTEXT 입력 처리) 검색어 변환 단위 테스트
 * 입력은 작업 이해 문서 3-3절의 실제 MySQL 실험 표와 같다.
 */
class FulltextKeywordTest {

    @ParameterizedTest(name = "[{0}] -> [{1}]")
    @CsvSource(delimiter = '|', quoteCharacter = '\'', value = {
            "나이키 | +나이키",
            "' 여성  셔츠 ' | +여성 +셔츠",
            "(가방 | +가방",
            "가방) | +가방",
            "-나이키 | +나이키",
            "C++ | +C",
            "\"가방 셔츠 | +가방 +셔츠",
            "\"가방 | +가방",
            "가방* | +가방",
            "~가방 | +가방",
            "<가방 | +가방",
            ">가방 | +가방",
            "@가방 | +가방",
            "+가방 | +가방"
    })
    @DisplayName("단어 안의 연산자 문자를 지운 뒤 단어마다 +를 붙인다 - I3")
    void removesOperatorCharacters(String keyword, String expected) {
        assertThat(FulltextKeyword.toBooleanMode(keyword)).isEqualTo(expected);
    }

    @ParameterizedTest(name = "[{0}]")
    @ValueSource(strings = {"-", "*", "\"", "()", "@", "( )", "+-"})
    @DisplayName("연산자 문자만 있으면 빈 문자열이 된다 - I3")
    void operatorOnlyKeywordBecomesEmpty(String keyword) {
        assertThat(FulltextKeyword.toBooleanMode(keyword)).isEmpty();
    }

    @ParameterizedTest(name = "[{0}]")
    @CsvSource(delimiter = '|', value = {
            "옷 | +옷",
            "(가방 셔츠) | +가방 +셔츠"
    })
    @DisplayName("빼고 남은 단어만 쓰며 1글자 단어도 그대로 둔다 - I3")
    void keepsRemainingWords(String keyword, String expected) {
        assertThat(FulltextKeyword.toBooleanMode(keyword)).isEqualTo(expected);
    }

    @ParameterizedTest(name = "[{0}]")
    @ValueSource(strings = {"가방 - 셔츠", "가방 () 셔츠"})
    @DisplayName("연산자 문자만 있는 단어는 버린다 - I3")
    void dropsOperatorOnlyWords(String keyword) {
        assertThat(FulltextKeyword.toBooleanMode(keyword)).isEqualTo("+가방 +셔츠");
    }
}
