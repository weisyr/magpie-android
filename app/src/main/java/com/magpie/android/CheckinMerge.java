package com.magpie.android;

/**
 * 一天一个账号一条签到记录的最终状态归并（纯逻辑，无 Android 依赖，
 * 可用 javac harness 直接测）。
 *
 * <p>以前去重键带 outcome 分桶：同一账号「需要验证码」和「签到成功
 * +300」是两条并存，后同步到的 done（credit=0）还会把 +300 的条目
 * 原地覆盖成黑字「已签到」。现在按最终状态归并：一个账号一天只留
 * 一条，等级高的胜出，低等级永远不降级高等级，可信积分取最大值
 * 不丢失（非成功记录带的数不算，见 trustedCredit）。
 *
 * <p>等级：claimed/done（真签到了）&gt; captcha/action_required/
 * own-app（等用户处理）&gt; failed（跑了没成）&gt; inactive/
 * ineligible（今天没活动/不满足条件）。未知 outcome 最低。
 */
final class CheckinMerge {

    private CheckinMerge() {
    }

    static int rank(String outcome) {
        if (outcome == null) {
            return 0;
        }
        switch (outcome) {
            case "claimed":
            case "done":
                return 40;
            case "captcha":
            case "action_required":
            case "own-app":
                return 30;
            case "failed":
                return 20;
            case "inactive":
            case "ineligible":
                return 10;
            default:
                return 0;
        }
    }

    static boolean isDoneGroup(String outcome) {
        return "claimed".equals(outcome) || "done".equals(outcome);
    }

    /**
     * 一条记录真正可信的到账数：只有 claimed/done 的 credit 算数，
     * inactive/failed 等状态上挂的 amount/credit 是活动配置，
     * 不是到账，绝不能并进成功记录（2026-12-31 实测：官方签到
     * 已关闭、卡片「今日无活动」，日志却挂着 +100000000）。
     *
     * <p>数值本身不做换算也不设上限：各家单位不同——WorkBuddy 是
     * 积分、美元额度站是美元、明珠Ai 是 token（一亿 token 是真
     * 到账），单位由 SignCenter 读记录 unit/msg 显示，数值原样保留。
     */
    static double trustedCredit(String outcome, double credit) {
        if (!isDoneGroup(outcome) || !(credit > 0)) {
            return 0;
        }
        return credit;
    }

    /** 归并结果：胜出的 outcome/credit，以及文本/时间要不要跟着新记录走。 */
    static final class Result {
        final String outcome;
        final double credit;
        /** 文本要重渲染（胜出方变了或积分变大了）；名字修正不算在这里。 */
        final boolean updateText;
        /** 时间换成新记录的时间；false = 保留旧条目的时间（胜出时刻）。 */
        final boolean updateTime;
        /** msg 用新记录的；false = 保留旧条目的 msg。 */
        final boolean useNewMsg;

        Result(String outcome, double credit, boolean updateText,
               boolean updateTime, boolean useNewMsg) {
            this.outcome = outcome;
            this.credit = credit;
            this.updateText = updateText;
            this.updateTime = updateTime;
            this.useNewMsg = useNewMsg;
        }
    }

    /**
     * 把新记录并进已有条目。oldOutcome 为 null/空表示还没有条目。
     * 积分取可信值里的最大值：done 同步不带积分时不许把 claimed
     * 的 +N 抹掉；inactive 等非成功记录带的数不算积分（见
     * trustedCredit），不许污染成功记录。
     *
     * <p>例外：最新状态是 inactive/ineligible（今日无活动/不满足
     * 条件）时，outcome 一并降为 inactive/ineligible 并清掉到账
     * 数——卡片已标记今日无活动，日志就该记「今日无签到活动」，
     * 不能还挂「签到成功」或一笔入账（2026-12-31 OmniAi：卡片
     * 今日无活动，日志先是 +100000000，清数后还剩「签到成功」）。
     * 之后真有 claimed 记录同步进来，等级更高会重新胜出。
     */
    static Result merge(String oldOutcome, double oldCredit,
                        String newOutcome, double newCredit) {
        String nw = newOutcome == null ? "" : newOutcome;
        if ("inactive".equals(nw) || "ineligible".equals(nw)) {
            // 例外的例外：已经真签到并带到账数（claimed+credit，
            // 如壳子点卡片抓到回执 +200）时，后同步进来的
            // inactive/ineligible（核心在手机上跑插件代签失败
            // 记的）绝不降级、绝不抹金额。
            if (isDoneGroup(oldOutcome)
                    && trustedCredit(oldOutcome, oldCredit) > 0) {
                return new Result(oldOutcome,
                        trustedCredit(oldOutcome, oldCredit),
                        false, false, false);
            }
            return new Result(nw, 0, true, true, true);
        }
        oldCredit = trustedCredit(oldOutcome, oldCredit);
        newCredit = trustedCredit(nw, newCredit);
        double credit = Math.max(oldCredit, newCredit);
        if (oldOutcome == null || oldOutcome.isEmpty()) {
            return new Result(nw, credit, true, true, true);
        }
        int ro = rank(oldOutcome);
        int rn = rank(nw);
        if (rn > ro) {
            return new Result(nw, credit, true, true, true);
        }
        if (rn < ro) {
            // 低等级不降级：只允许积分变大时重渲染，时间/msg 都留旧的
            return new Result(oldOutcome, credit, credit > oldCredit,
                    false, false);
        }
        if (isDoneGroup(oldOutcome)) {
            // claimed 与 done 是同一件事：任一是 claimed 就显示 claimed，
            // 积分取最大；时间保留先签到的那次（claimed 胜出时刻）。
            // 新记录带来更大真实积分时连 msg/unit 一起换，保证单位对得上。
            String merged = ("claimed".equals(oldOutcome)
                    || "claimed".equals(nw)) ? "claimed" : "done";
            boolean outcomeChanged = !merged.equals(oldOutcome);
            boolean betterCredit = credit > oldCredit && newCredit > 0;
            return new Result(merged, credit,
                    outcomeChanged || betterCredit || credit > 0,
                    outcomeChanged, betterCredit);
        }
        // 同等级非 done：最新一条说了算（failed 换失败原因、
        // captcha 换 own-app 等），时间跟着走
        return new Result(nw, credit, true, true, true);
    }

    private static final java.util.regex.Pattern AMOUNT_RE =
            java.util.regex.Pattern.compile(
                    "\\+\\s*([0-9]+(?:\\.[0-9]+)?)\\s*"
                            + "(亿token|万token|token|积分|额度|credits?|points?)",
                    java.util.regex.Pattern.CASE_INSENSITIVE);

    /**
     * 从文本（msg 或已渲染的日志 text）解析「+N积分 / +1亿token / +100credits」
     * 的真实数额；亿/万 token 折成基础 token 数值。解析不到返回 0。
     */
    static double parseAmount(String s) {
        if (s == null || s.isEmpty()) {
            return 0;
        }
        java.util.regex.Matcher m = AMOUNT_RE.matcher(s);
        if (!m.find()) {
            return 0;
        }
        try {
            double v = Double.parseDouble(m.group(1));
            String u = m.group(2).toLowerCase(java.util.Locale.US);
            if (u.startsWith("亿")) {
                v *= 100000000d;
            } else if (u.startsWith("万")) {
                v *= 10000d;
            }
            return v > 0 ? v : 0;
        } catch (Exception ignored) {
            return 0;
        }
    }

    /** outcome + credit → 日志 kind（credit 绿 / ok / fail / info）。 */
    static String kindOf(String outcome, double credit) {
        if (isDoneGroup(outcome)) {
            return credit > 0 ? "credit" : "ok";
        }
        switch (outcome == null ? "" : outcome) {
            case "captcha":
            case "action_required":
            case "own-app":
            case "failed":
                return "fail";
            default:
                return "info";
        }
    }
}
