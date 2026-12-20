package com.jishop.productscore.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * 인기 상품 점수 설정(ProductScoreProperties)을 Spring 빈으로 등록한다.
 */
@Configuration
@EnableConfigurationProperties(ProductScoreProperties.class)
public class ProductScoreConfig {
}
