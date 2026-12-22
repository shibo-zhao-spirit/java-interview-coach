package com.shibo.coach.ai;

import java.math.BigDecimal;

/** 百炼 deepseek-v4.1-flash 北京忙时原价。单位为微元，不抵扣缓存、免费额度或折扣。 */
final class AiCost {
    private AiCost() {}

    static long micros(long inputTokens, long outputTokens) {
        return 2L * inputTokens + 8L * outputTokens;
    }

    static long limit(String yuan) {
        if (yuan == null || !yuan.strip().matches("[0-9]{1,13}([.][0-9]{1,6})?")) return 0;
        try {
            long amount = new BigDecimal(yuan.strip()).movePointRight(6).longValueExact();
            return amount <= Long.MAX_VALUE / 2 ? amount : 0;
        } catch (ArithmeticException ex) {
            return 0;
        }
    }
}
