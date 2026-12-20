package com.jishop.productscore.service;

import com.jishop.product.domain.Product;
import com.jishop.productscore.dto.ProductScoreResult;

import java.math.BigDecimal;
import java.util.List;

public interface ProductScoreService {
    List<ProductScoreResult> calculateScores(List<Product> products);
    BigDecimal normalizeScore(int value, int maxValue);
}
