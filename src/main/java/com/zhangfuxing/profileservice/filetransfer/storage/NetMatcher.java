package com.zhangfuxing.profileservice.filetransfer.storage;

import java.net.InetAddress;

/**
 * IPv4 / IPv6 的 IP 与 CIDR 匹配。
 *
 * <p>只做两件事：精确匹配和网段匹配。不引第三方 IP 库——限速与配额的规则通常就几十条，
 * 按地址位比较足够，也更可控。IPv6 用同一套逻辑处理（按字节 + 前缀位）。</p>
 */
public final class NetMatcher {

    private NetMatcher() {
    }

    /**
     * 规则是否命中该地址。
     *
     * @param rule 单个 IP（{@code 10.0.0.5}）或 CIDR（{@code 10.20.0.0/16}）
     * @param ip   客户端地址
     */
    public static boolean matches(String rule, String ip) {
        if (rule == null || ip == null) {
            return false;
        }
        String pattern = rule.trim();
        String address = ip.trim();
        if (pattern.isEmpty() || address.isEmpty()) {
            return false;
        }
        if (pattern.equals(address)) {
            return true;
        }
        int slash = pattern.indexOf('/');
        if (slash < 0) {
            return false;
        }
        try {
            byte[] network = InetAddress.getByName(pattern.substring(0, slash)).getAddress();
            byte[] actual = InetAddress.getByName(address).getAddress();
            if (network.length != actual.length) {
                return false;
            }
            int prefix = Integer.parseInt(pattern.substring(slash + 1).trim());
            if (prefix < 0 || prefix > network.length * 8) {
                return false;
            }
            int fullBytes = prefix / 8;
            for (int i = 0; i < fullBytes; i++) {
                if (network[i] != actual[i]) {
                    return false;
                }
            }
            int restBits = prefix % 8;
            if (restBits == 0) {
                return true;
            }
            int mask = (0xFF << (8 - restBits)) & 0xFF;
            return (network[fullBytes] & mask) == (actual[fullBytes] & mask);
        } catch (Exception e) {
            // 规则写错时按「不命中」处理，不让一条坏规则影响整体
            return false;
        }
    }

    /**
     * 规则的精确程度，用于「最具体优先」排序：精确 IP 最高，前缀越长越高。
     */
    public static int specificity(String rule) {
        if (rule == null) {
            return -1;
        }
        String pattern = rule.trim();
        int slash = pattern.indexOf('/');
        if (slash < 0) {
            return 128;
        }
        try {
            return Integer.parseInt(pattern.substring(slash + 1).trim());
        } catch (NumberFormatException e) {
            return -1;
        }
    }
}
