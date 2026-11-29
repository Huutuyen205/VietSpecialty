package com.vietspecialty.chat;

import com.vietspecialty.config.AppProperties;
import com.vietspecialty.service.ai.VietSpecialtyRagEngine;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.*;

/** AI-02: các pattern ngân sách trước đây viết có dấu nhưng áp dụng trên văn bản đã bỏ dấu nên không bao giờ khớp. */
class BudgetParsingTest {

    private final VietSpecialtyRagEngine engine = new VietSpecialtyRagEngine(new AppProperties());

    @ParameterizedTest(name = "\"{0}\" -> max {1}")
    @CsvSource(delimiter = '|', value = {
            "món mặn dưới 100k|100000",
            "mon man duoi 100k|100000",
            "tối đa 250 nghìn|250000",
            "không quá 1,5 triệu|1500000",
            "tầm 300.000đ|300000"
    })
    void maxBudgetParsedWithAndWithoutAccents(String msg, long expectedMax) {
        var f = engine.extractBudgetFilter(msg);
        assertNotNull(f.maxPrice(), msg);
        assertEquals(expectedMax, f.maxPrice().longValue());
    }

    @Test
    void rangeAndMinBudget() {
        var range = engine.extractBudgetFilter("từ 100k đến 300k");
        assertEquals(100000, range.minPrice().longValue());
        assertEquals(300000, range.maxPrice().longValue());
        var min = engine.extractBudgetFilter("trên 500k");
        assertEquals(500000, min.minPrice().longValue());
        assertNull(min.maxPrice());
    }

    @Test
    void noBudgetWhenNoAmount() {
        assertFalse(engine.extractBudgetFilter("tôi muốn mua 2 hộp trà").hasConstraint());
        assertFalse(engine.extractBudgetFilter("xin chào").hasConstraint());
    }
}
