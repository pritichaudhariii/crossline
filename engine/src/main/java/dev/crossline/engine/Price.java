package dev.crossline.engine;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * Prices are longs in units of 1/10,000 of a dollar, the resolution US equities trade at. Comparing
 * longs keeps binary floating point out of the question "did 187.30 reach 187.30?".
 */
public final class Price {
    public static final int SCALE = 4;

    private Price() {}

    public static long fromDecimal(BigDecimal dollars) {
        return dollars.setScale(SCALE, RoundingMode.HALF_EVEN).unscaledValue().longValueExact();
    }

    public static BigDecimal toDecimal(long units) {
        return BigDecimal.valueOf(units, SCALE);
    }
}
