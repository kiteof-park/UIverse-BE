package com.jishop.popular;

import java.util.Arrays;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * 검색어를 FULLTEXT BOOLEAN MODE 검색어로 바꾼다.
 * 검색어 저장(SearchServiceImpl)과 인기 상품 후보 찾기(PopularCalculationServiceImpl)가 함께 쓴다.
 * 두 곳이 같은 규칙을 써야 저장한 검색어와 후보를 찾는 검색어가 같아진다.
 *
 * 단어 안의 BOOLEAN MODE 연산자 문자는 지운다.
 * 지우지 않으면 MySQL이 연산자로 읽어, 예를 들어 "(가방"은 오류 없이 결과가 0개가 된다.
 *
 * 1글자 단어는 그대로 둔다.
 * MySQL ngram_token_size가 2라서 1글자는 FULLTEXT로 찾지 못한다(DB 설정 한계).
 */
public final class FulltextKeyword {

    /** BOOLEAN MODE 연산자 문자: + - * " ( ) ~ < > @ */
    private static final Pattern OPERATOR_CHARACTERS = Pattern.compile("[+\\-*\"()~<>@]");

    private FulltextKeyword() {
    }

    /**
     * 공백으로 나눈 단어마다 연산자 문자를 지우고 앞에 +를 붙인다.
     * 연산자 문자를 지우고 남은 게 없는 단어는 버린다.
     *
     * @param keyword   null이 아닌 검색어
     * @return          BOOLEAN MODE 검색어, 남은 단어가 없으면 빈 문자열
     */
    public static String toBooleanMode(String keyword) {
        return Arrays.stream(keyword.trim().split("\\s+"))
                .map(word -> OPERATOR_CHARACTERS.matcher(word).replaceAll(""))
                .filter(word -> !word.isBlank())
                .map(word -> "+" + word)
                .collect(Collectors.joining(" "));
    }
}
