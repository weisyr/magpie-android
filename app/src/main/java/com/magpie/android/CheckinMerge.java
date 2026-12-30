package com.magpie.android;

/**
 * 一天一个账号一条签到记录的最终状态归并（纯逻辑，无 Android 依赖，
 * 可用 javac harness 直接测）。
 *
 * <p>以前去重键带 outcome 分桶：同一账号「需要验证码」和「签到成功
 * +300」是两条并存，后同步到的 done（credit=0）还会把 +300 的条目
 * 原地覆盖成黑字「已签到」。现在按最终状态归并：一个账号一天只留
 * 一条，等级高的胜出，低等级永远不降级高等级，积分取见过的最大值
 * 不丢失。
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
     * 积分永远取最大值：done 同步不带积分时不许把 claimed 的 +N 抹掉。
     */
    static Result merge(String oldOutcome, double oldCredit,
                        String newOutcome, double newCredit) {
        String nw = newOutcome == null ? "" : newOutcome;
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
            // 积分取最大；时间保留先签到的那次（claimed 胜出时刻）
            String merged = ("claimed".equals(oldOutcome)
                    || "claimed".equals(nw)) ? "claimed" : "done";
            boolean outcomeChanged = !merged.equals(oldOutcome);
            return new Result(merged, credit,
                    outcomeChanged || credit > oldCredit,
                    outcomeChanged, false);
        }
        // 同等级非 done：最新一条说了算（failed 换失败原因、
        // captcha 换 own-app 等），时间跟着走
        return new Result(nw, credit, true, true, true);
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
