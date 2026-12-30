package com.magpie.android;

import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 账号名变体登记表（纯逻辑，无 Android 依赖，可用 javac
 * harness 直接测）。
 *
 * <p>同一个账号在不同来源读到的名字经常不对称：quotas 行是
 * 重命名 alias（蚊子），落盘记录是 raccoon#hash，plugin-auth
 * 是手机号，state 又是另一个 name。只按一种名字对账号必然
 * 对不上、重复入队、日志记两条。这里把每个账号能读到的几种
 * 名字全部记进同一个变体集，任一变体命中同一家族
 * （vendorOf 归一）里的唯一账号，就认作同一个账号，统一到
 * 一个 canonical 身份（队列 id / 日志去重都用它）。
 *
 * <p>歧义保护：一个变体被同家族两个不同账号共用（比如两个
 * 账号显示名相同），这个变体标为歧义，不再用来匹配任何人；
 * 精确身份键命中优先于变体命中。宁可不对，不猜错合并。
 */
final class AccountNames {

    private AccountNames() {
    }

    /** family → canonical → 变体集（小写）。 */
    private static final Map<String, Map<String, Set<String>>> BY_FAMILY =
            new LinkedHashMap<>();
    /** family → 歧义变体集（被多个账号共用，不参与匹配）。 */
    private static final Map<String, Set<String>> AMBIGUOUS =
            new LinkedHashMap<>();
    /** 最近的歧义记录，驱动层拿去记轨迹。 */
    private static final List<String> AMBIGUITY_LOG = new ArrayList<>();

    static String norm(String s) {
        return s == null ? "" : s.trim().toLowerCase(Locale.US);
    }

    private static Map<String, Set<String>> family(String family) {
        return BY_FAMILY.computeIfAbsent(norm(family),
                k -> new LinkedHashMap<>());
    }

    private static Set<String> ambiguous(String family) {
        return AMBIGUOUS.computeIfAbsent(norm(family),
                k -> new LinkedHashSet<>());
    }

    /**
     * 登记一个账号的全部可读名字，返回 canonical 身份。
     * exactIdentity 是来源给的身份键（checkinKey 身份段 /
     * plugin-auth 键 / 落盘身份），精确命中优先；否则任一
     * 非歧义变体命中同家族唯一账号就并入那个账号。
     */
    static synchronized String harvest(String family,
                                       String exactIdentity,
                                       Iterable<String> variants) {
        return harvest(family, exactIdentity, variants, false);
    }

    /**
     * exactIsKey=true 表示 exactIdentity 是账号键（checkinKey
     * 身份段/plugin-auth 键/落盘键）：键没登记过就是一个新账号，
     * 不许靠共用显示名并进别的账号，共用名标歧义。键本身已是
     * 某账号的变体时才并入那个账号。
     */
    static synchronized String harvest(String family,
                                       String exactIdentity,
                                       Iterable<String> variants,
                                       boolean exactIsKey) {
        String fam = norm(family);
        String exact = exactIdentity == null ? ""
                : exactIdentity.trim();
        Set<String> vars = new LinkedHashSet<>();
        if (variants != null) {
            for (String v : variants) {
                String n = norm(v);
                if (!n.isEmpty()) {
                    vars.add(n);
                }
            }
        }
        if (!exact.isEmpty()) {
            vars.add(norm(exact));
        }
        if (fam.isEmpty() || vars.isEmpty()) {
            return exact;
        }
        Map<String, Set<String>> accounts = family(fam);
        Set<String> amb = ambiguous(fam);
        String canonical = null;
        // 精确身份键优先
        for (String c : accounts.keySet()) {
            if (c.equalsIgnoreCase(exact)) {
                canonical = c;
                break;
            }
        }
        if (canonical == null && exactIsKey
                && !exact.isEmpty()) {
            // 键本身已登记为某账号变体才并入；没登记过是新账号
            for (Map.Entry<String, Set<String>> e
                    : accounts.entrySet()) {
                if (e.getValue().contains(norm(exact))) {
                    canonical = e.getKey();
                    break;
                }
            }
            if (canonical == null) {
                canonical = exact;
            }
        }
        if (canonical == null) {
            Set<String> hits = new LinkedHashSet<>();
            for (Map.Entry<String, Set<String>> e
                    : accounts.entrySet()) {
                for (String v : vars) {
                    if (!amb.contains(v)
                            && e.getValue().contains(v)) {
                        hits.add(e.getKey());
                        break;
                    }
                }
            }
            if (hits.size() == 1) {
                canonical = hits.iterator().next();
            } else if (hits.size() > 1) {
                AMBIGUITY_LOG.add(fam + " 变体同时命中 " + hits
                        + "，不合并，按精确身份 " + exact + " 单独记");
            }
        }
        if (canonical == null) {
            canonical = exact.isEmpty()
                    ? vars.iterator().next() : exact;
        }
        Set<String> mine = accounts.computeIfAbsent(canonical,
                k -> new LinkedHashSet<>());
        for (String v : vars) {
            // 变体已被同家族另一个账号占用：标歧义，两边都
            // 不再靠它匹配（精确身份键本身除外，它只属于自己）
            boolean shared = false;
            for (Map.Entry<String, Set<String>> e
                    : accounts.entrySet()) {
                if (!e.getKey().equals(canonical)
                        && e.getValue().contains(v)) {
                    shared = true;
                    break;
                }
            }
            if (shared && !v.equals(norm(canonical))) {
                if (amb.add(v)) {
                    AMBIGUITY_LOG.add(fam + " 变体「" + v
                            + "」被多个账号共用，标歧义不参与匹配");
                }
                continue;
            }
            mine.add(v);
        }
        return canonical;
    }

    /**
     * 只查不登记：任一非歧义变体命中同家族唯一账号返回其
     * canonical；命中多个或没命中返回 null。
     */
    static synchronized String lookup(String family,
                                      Iterable<String> variants) {
        String fam = norm(family);
        Map<String, Set<String>> accounts = BY_FAMILY.get(fam);
        if (accounts == null || variants == null) {
            return null;
        }
        Set<String> amb = ambiguous(fam);
        Set<String> hits = new LinkedHashSet<>();
        for (String v0 : variants) {
            String v = norm(v0);
            if (v.isEmpty() || amb.contains(v)) {
                continue;
            }
            for (Map.Entry<String, Set<String>> e
                    : accounts.entrySet()) {
                if (e.getKey().equalsIgnoreCase(v)
                        || e.getValue().contains(v)) {
                    hits.add(e.getKey());
                }
            }
        }
        return hits.size() == 1 ? hits.iterator().next() : null;
    }

    /** 某账号已登记的全部变体（含 canonical 本身）。 */
    static synchronized Set<String> variantsOf(String family,
                                               String canonical) {
        Set<String> out = new LinkedHashSet<>();
        Map<String, Set<String>> accounts = BY_FAMILY.get(norm(family));
        if (accounts != null && canonical != null) {
            Set<String> vars = accounts.get(canonical);
            if (vars != null) {
                out.addAll(vars);
            }
        }
        if (canonical != null && !canonical.isEmpty()) {
            out.add(norm(canonical));
        }
        return out;
    }

    /** 两个名字在同家族是不是同一个账号（任一变体同 canonical）。 */
    static synchronized boolean sameAccount(String family, String a,
                                            String b) {
        if (a == null || b == null) {
            return false;
        }
        if (a.equalsIgnoreCase(b)) {
            return true;
        }
        List<String> va = new ArrayList<>();
        va.add(a);
        List<String> vb = new ArrayList<>();
        vb.add(b);
        String ca = lookup(family, va);
        String cb = lookup(family, vb);
        return ca != null && ca.equals(cb);
    }

    static synchronized List<String> drainAmbiguityLog() {
        List<String> out = new ArrayList<>(AMBIGUITY_LOG);
        AMBIGUITY_LOG.clear();
        return out;
    }

    /** 序列化成一行一条：family \t canonical \t 变体...（URL 编码）。 */
    static synchronized String serialize() {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, Map<String, Set<String>>> f
                : BY_FAMILY.entrySet()) {
            for (Map.Entry<String, Set<String>> e
                    : f.getValue().entrySet()) {
                sb.append(enc(f.getKey())).append('\t')
                        .append(enc(e.getKey()));
                for (String v : e.getValue()) {
                    sb.append('\t').append(enc(v));
                }
                sb.append('\n');
            }
        }
        for (Map.Entry<String, Set<String>> f : AMBIGUOUS.entrySet()) {
            for (String v : f.getValue()) {
                sb.append("!\t").append(enc(f.getKey())).append('\t')
                        .append(enc(v)).append('\n');
            }
        }
        return sb.toString();
    }

    static synchronized void deserialize(String data) {
        BY_FAMILY.clear();
        AMBIGUOUS.clear();
        if (data == null || data.isEmpty()) {
            return;
        }
        for (String line : data.split("\n")) {
            if (line.isEmpty()) {
                continue;
            }
            String[] parts = line.split("\t", -1);
            if (parts.length >= 3 && "!".equals(parts[0])) {
                ambiguous(dec(parts[1])).add(dec(parts[2]));
                continue;
            }
            if (parts.length < 2) {
                continue;
            }
            String fam = dec(parts[0]);
            String canonical = dec(parts[1]);
            Set<String> vars = family(fam).computeIfAbsent(canonical,
                    k -> new LinkedHashSet<>());
            vars.add(norm(canonical));
            for (int i = 2; i < parts.length; i++) {
                String v = dec(parts[i]);
                if (!v.isEmpty()) {
                    vars.add(v);
                }
            }
        }
    }

    private static String enc(String s) {
        try {
            return URLEncoder.encode(s == null ? "" : s, "UTF-8");
        } catch (UnsupportedEncodingException e) {
            return s == null ? "" : s;
        }
    }

    private static String dec(String s) {
        try {
            return URLDecoder.decode(s == null ? "" : s, "UTF-8");
        } catch (Exception e) {
            return s == null ? "" : s;
        }
    }
}
