package com.github.tvbox.osc.util;

import java.util.Calendar;
import java.util.TimeZone;

/**
 * 农历日期（"九月初五"），首页大钟旁显示。
 * v2.1.120 halo-tv 移植：整体移植自 aerial-tv lite Lunar.kt（MIT），
 * 年表（1901-2100，由 macOS 中国日历生成）照抄；用 Calendar 代替 java.time
 * （老电视 Android 4.x 无 java.time）。
 */
public final class LunarUtil {

    private static final int FIRST_YEAR = 1901;

    private static final int[] YEARS = {
            0x667520, 0x50ea50, 0x3b64a5, 0x6064b0, 0x48a9b0, 0x335564, 0x5a56a0, 0x44b590, 0x2d7522, 0x547520,
            0x3db256, 0x64b250, 0x4ca4b0, 0x352ab5, 0x5caad0, 0x4856a0, 0x2eb692, 0x56da90, 0x43d927, 0x68d920,
            0x50d250, 0x39a4d5, 0x60a560, 0x4a2b60, 0x315b54, 0x5a6d40, 0x44ea90, 0x2fe922, 0x54e920, 0x3cd266,
            0x6252b0, 0x4ca570, 0x352b65, 0x5cb5a0, 0x486d40, 0x30ec93, 0x567490, 0x3f6937, 0x66a930, 0x5052b0,
            0x36a5b6, 0x5eaad0, 0x4a56a0, 0x33b554, 0x5aba40, 0x44b490, 0x2da932, 0x54a950, 0x3b52d7, 0x625360,
            0x4caad0, 0x375aa5, 0x5c5b20, 0x46da50, 0x31d4a3, 0x58d4a0, 0x3ea958, 0x64a970, 0x505560, 0x38ab56,
            0x5ead50, 0x4a6d20, 0x32ea54, 0x5aea50, 0x4464a0, 0x2ac973, 0x52a9b0, 0x3d55a7, 0x6256a0, 0x4cb690,
            0x377525, 0x5eb520, 0x46b250, 0x2f64b4, 0x56a4b0, 0x3f4ab8, 0x642ad0, 0x4e56d0, 0x38b696, 0x60da90,
            0x4ad920, 0x33d254, 0x5ad250, 0x45a4da, 0x68a560, 0x522b60, 0x3a5b56, 0x626d50, 0x4cea90, 0x37e925,
            0x5ee920, 0x48d260, 0x2ea563, 0x54a570, 0x3f4d68, 0x6635a0, 0x4e6d50, 0x396c95, 0x607490, 0x4a6930,
            0x3152b4, 0x5852b0, 0x42a5b0, 0x2d55a2, 0x5256a0, 0x3bb557, 0x64ba40, 0x4eb490, 0x35a935, 0x5ca950,
            0x4652d0, 0x2eaad4, 0x54ab50, 0x3f5aa9, 0x665d20, 0x50da50, 0x39d4a6, 0x60d4a0, 0x4ac950, 0x3352e4,
            0x585560, 0x42ab50, 0x2d5b22, 0x546d20, 0x3aea56, 0x627250, 0x4c64b0, 0x34c975, 0x5acab0, 0x4655a0,
            0x2ead63, 0x56b690, 0x3f752b, 0x66b520, 0x50b250, 0x39a4b6, 0x5ea4b0, 0x484ab0, 0x3055b5, 0x585ad0,
            0x42b6a0, 0x2db522, 0x54d920, 0x3dd257, 0x62d250, 0x4ca550, 0x354ad5, 0x5c4b60, 0x445b50, 0x2edaa3,
            0x56ec90, 0x43e928, 0x66e920, 0x50d260, 0x38a566, 0x5ea570, 0x484d60, 0x306d54, 0x587550, 0x447490,
            0x2ae933, 0x526930, 0x3b52b7, 0x6252b0, 0x4aa5b0, 0x3555a5, 0x5c56a0, 0x46b650, 0x2f74a4, 0x56b4a0,
            0x3fa958, 0x66a950, 0x4e52d0, 0x36aad6, 0x5eab50, 0x4a5aa0, 0x30ba54, 0x58da50, 0x44d4a0, 0x2dc953,
            0x52c960, 0x3b94e7, 0x625560, 0x4cab50, 0x355b25, 0x5c6d20, 0x46ea50, 0x30e4a4, 0x5468b0, 0x3cc978,
            0x644ab0, 0x4e55b0, 0x36ad66, 0x5eb6a0, 0x4a7520, 0x337254, 0x58b250, 0x42a8b0, 0x2b49b2, 0x524ab0,
    };

    private static final String[] MONTHS = {"正", "二", "三", "四", "五", "六", "七", "八", "九", "十", "冬", "腊"};
    private static final String[] TENS = {"初", "十", "廿", "三"};
    private static final String[] UNITS = {"一", "二", "三", "四", "五", "六", "七", "八", "九", "十"};
    private static final TimeZone UTC = TimeZone.getTimeZone("UTC");
    private static final long DAY_MS = 86_400_000L;

    /** 本地日期 cal 的农历（如"九月初五"）；1901-2100 之外返回 null。 */
    public static String text(Calendar cal) {
        int year = cal.get(Calendar.YEAR);
        long day = epochDay(year, cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH));
        int i = year - FIRST_YEAR;
        if (i >= YEARS.length) return null;
        // 春节前还属于上一个农历年（上一个农历年从去年腊月/今年正月前后开始）
        if (i >= 0 && day < newYear(i)) i--;
        if (i < 0) return null;
        int info = YEARS[i];
        int left = (int) (day - newYear(i));
        int leapAfter = info & 0xf;
        int count = leapAfter == 0 ? 12 : 13;
        for (int k = 0; k < count; k++) {
            int len = ((info >> (4 + k)) & 1) == 1 ? 30 : 29;
            if (left < len) {
                int month = (leapAfter == 0 || k < leapAfter) ? k + 1 : k;
                boolean leap = leapAfter != 0 && k == leapAfter;
                int d = left + 1;
                String days;
                if (d == 10) days = "初十";
                else if (d == 20) days = "二十";
                else if (d == 30) days = "三十";
                else days = TENS[d / 10] + UNITS[d % 10 - 1];
                return (leap ? "闰" : "") + MONTHS[month - 1] + "月" + days;
            }
            left -= len;
        }
        return null;
    }

    /** 农历年 info 的编码：22-23 位=春节月，17-21 位=春节日，0-15 位=13 个月的大小月，0xf=闰月位 */
    private static long newYear(int i) {
        int info = YEARS[i];
        return epochDay(FIRST_YEAR + i, (info >> 22) & 0x3, (info >> 17) & 0x1f);
    }

    /** 1970-01-01 起的天数（month 从 0 计，UTC）。 */
    private static long epochDay(int year, int month, int day) {
        Calendar c = Calendar.getInstance(UTC);
        c.clear();
        c.set(year, month, day);
        return c.getTimeInMillis() / DAY_MS;
    }

    private LunarUtil() {
    }
}
