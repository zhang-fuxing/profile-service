package com.zhangfuxing.profileservice.gateway.request;

import com.zhangfuxing.profileservice.gateway.support.GatewayException;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.ThreadLocalRandom;

/**
 * {@code ${fake:...}} 的假数据生成。与占位符语法解析解耦，便于后续独立扩充数据种类。
 */
final class FakeDataGenerator {

    private static final String[] SURNAMES = {
            "赵", "钱", "孙", "李", "周", "吴", "郑", "王", "冯", "陈",
            "褚", "卫", "蒋", "沈", "韩", "杨", "朱", "秦", "尤", "许"};

    private static final String[] GIVEN_NAMES = {
            "子涵", "雨桐", "浩然", "思远", "欣怡", "梓萱", "宇航", "嘉怡",
            "明轩", "若曦", "俊杰", "诗涵", "天佑", "梦琪", "志强", "佳琪",
            "文博", "静怡", "晨曦", "雅婷"};

    private static final String[] PHONE_PREFIXES = {
            "130", "131", "132", "133", "135", "136", "137", "138", "139",
            "150", "151", "152", "155", "156", "157", "158", "159",
            "176", "177", "178", "180", "181", "182", "183", "185", "186", "187", "188", "189"};

    private static final String[] ID_AREAS = {
            "110101", "110105", "310101", "310104", "440106", "440305",
            "330106", "320102", "420106", "510107", "610113", "370102"};

    private static final int[] ID_WEIGHTS = {7, 9, 10, 5, 8, 4, 2, 1, 6, 3, 7, 9, 10, 5, 8, 4, 2};

    private static final char[] ID_CHECKSUM = {'1', '0', 'X', '9', '8', '7', '6', '5', '4', '3', '2'};

    private FakeDataGenerator() {
    }

    static Object generate(String kind) {
        if (kind == null || kind.isBlank()) {
            return null;
        }
        ThreadLocalRandom random = ThreadLocalRandom.current();
        if (kind.equals("name")) {
            return SURNAMES[random.nextInt(SURNAMES.length)]
                    + GIVEN_NAMES[random.nextInt(GIVEN_NAMES.length)];
        }
        if (kind.equals("phone")) {
            return PHONE_PREFIXES[random.nextInt(PHONE_PREFIXES.length)]
                    + String.format("%08d", random.nextInt(100_000_000));
        }
        if (kind.equals("id-card")) {
            return idCard(random);
        }
        if (kind.startsWith("date:")) {
            return date(kind.substring("date:".length()));
        }
        throw new GatewayException(500, "INVALID_PLACEHOLDER",
                "fake 用法: ${fake:name} / ${fake:phone} / ${fake:id-card} / ${fake:date:±n}");
    }

    private static String idCard(ThreadLocalRandom random) {
        String area = ID_AREAS[random.nextInt(ID_AREAS.length)];
        LocalDate birthday = LocalDate.now()
                .minusYears(18 + random.nextInt(43))
                .minusDays(random.nextInt(365));
        String serial = String.format("%03d", random.nextInt(1000));
        String first17 = area + birthday.format(DateTimeFormatter.BASIC_ISO_DATE) + serial;
        int sum = 0;
        for (int i = 0; i < 17; i++) {
            sum += Character.digit(first17.charAt(i), 10) * ID_WEIGHTS[i];
        }
        return first17 + ID_CHECKSUM[sum % 11];
    }

    private static String date(String spec) {
        String value = spec == null ? "" : spec.trim();
        int colon = value.indexOf(':');
        String offsetPart = colon > 0 ? value.substring(0, colon) : value;
        String pattern = colon > 0 ? value.substring(colon + 1) : "yyyy-MM-dd";
        try {
            long offset = offsetPart.isEmpty() ? 0 : Long.parseLong(offsetPart.replace("+", ""));
            return LocalDate.now().plusDays(offset).format(DateTimeFormatter.ofPattern(pattern));
        } catch (Exception ex) {
            throw new GatewayException(500, "INVALID_PLACEHOLDER",
                    "fake:date 用法: ${fake:date:-7} 或 ${fake:date:+3:yyyyMMdd}");
        }
    }
}
