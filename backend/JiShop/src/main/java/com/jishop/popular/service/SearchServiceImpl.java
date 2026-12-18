package com.jishop.popular.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jishop.popular.PopularRedisKeys;
import com.jishop.product.repository.ProductRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.stream.Collectors;

@Slf4j
@Service
@Transactional
@RequiredArgsConstructor
public class SearchServiceImpl implements SearchService {

    private final ProductRepository productRepository;              // 상품DB 검증
    private final RedisTemplate<String, Object> redisTemplate;      // Redis에 검색어 저장(key-value)
    private final ObjectMapper objectMapper;                        // 로그 -> json 변환

    /**
     * 검색어 처리 메서드
     *
     * 사용자가 입력한 검색어에 대해
     * 1. 검색어 유효성 검사 - 유효하지 않은 값(null, 빈 값)
     * 2. 검색어와 상품 데이터와 관련있는지 확인
     * 3. 유효한 검색어인 경우 Redis에 저장 - 현재 시간대별 누적 검색 횟수 저장
     * 4. 로그 데이터 생성 후 Logback을 통해 Logstash로 전송 - Elasticsearch에 저장
     *
     * @param keyword       사용자가 입력한 검색어
     * @param clientIp      클라이언트ip
     * @return              검색어가 유효하고 처리되었다면 true, 아니면 false
     */
    @Override
    public boolean processSearch(String keyword, String clientIp) {
        // 검증을 전처리보다 먼저 한다
        // 전처리(trim)는 null을 받으면 NPE가 난다
        if(!isValidKeyword(keyword)){
            log.info("유효하지 않은 검색어: {}", keyword);
            return false;
        }

        keyword = convertToBooleanString(keyword);

        if(!isRelatedToSaleProduct(keyword)){
            log.info("상품 또는 쇼핑몰과 연관성이 없는 검색어: {}", keyword);
            return false;
        }

        // 검색어 검증이 완료되면, 검색어를 Redis에 저장
        saveKeyword(keyword, LocalDateTime.now());

        // ♻️ 배포를 위해 Logstash(ELK) 제거
        // 로그 데이터 생성 및 전송 - 검색어, 사용자IP, 타임스탬프
//        Map<String, Object> logData = new HashMap<>();
//        logData.put("keyword", keyword);
//        logData.put("clientIp", clientIp);
//        logData.put("timestamp", System.currentTimeMillis());
//
//        // 로그 데이터(Map)를 JSON으로 구워서 Logstash로 전송
//        try{
//            String logJson = objectMapper.writeValueAsString(logData);
//            LoggerFactory.getLogger(SearchServiceImpl.class).info(logJson);
//        } catch (JsonProcessingException e){
//            e.printStackTrace();
//        }

        return true;
    }

    /**
     * 검색어를 시간대별 Redis ZSet에 저장
     * 00분 ~ 55분 까지는 메인 키에 저장 - 상품 계산에 사용
     * 56분 ~ 59분 까지는 여분(gap) 키에 저장 - 다음 시간대 상품 계산에 사용
     * 상품 계산 작업 처리 시간을 확보해 매 시간(정각)마다 계산된 데이터를 제공
     * 다음 시간대에서도 사용할 수 있도록 저장한 키에 TTL 2시간 설정
     *
     * @param keyword   검증이 끝난 검색어
     * @param now       검색 시각
     */
    void saveKeyword(String keyword, LocalDateTime now) {
        String currentHour = PopularRedisKeys.hour(now);

        // ♻️ 시연 및 테스트를 위해 Redis Key를 5분 단위로 생성
//        String minuteKey = now.format(DateTimeFormatter.ofPattern("yyyyMMddHHmm")).substring(0,11) + "0";

        String key = now.getMinute() > 55
                ? PopularRedisKeys.gap(currentHour)
                : PopularRedisKeys.main(currentHour);

        redisTemplate.opsForZSet().incrementScore(key, keyword, 1.0);
        redisTemplate.expire(key, PopularRedisKeys.KEYWORD_TTL);
    }

    /**
     * 검색어 유효성 검사 메서드
     * - null 체크, 빈 값 체크
     *
     * @param keyword   입력받은 검색어
     * @return          유효하면 true, 아니면 false
     */
    @Override
    public boolean isValidKeyword(String keyword) {
        if(keyword == null || keyword.trim().isEmpty()){
            return false;
        }

        return true;
    }

    /**
     * 검색어와 상품 데이터 관련성 확인 메서드
     *
     * @param keyword   입력받은 검색어
     * @return          관련 상품 또는 쇼핑몰이 존재하면 true, 아니면 false
     */
    @Override
    public boolean isRelatedToSaleProduct(String keyword) {
        // 인기 상품 후보와 같은 노출 조건으로 확인해, 보여 줄 상품이 있는 검색어만 집계한다
        return productRepository.existsPopularCandidateByFulltext(keyword) > 0;
    }

    /**
     * 검색어 전처리 메서드
     * 검색어 유효성 검사 시 fulltext index를 boolean mode로 사용하기 위함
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
}
