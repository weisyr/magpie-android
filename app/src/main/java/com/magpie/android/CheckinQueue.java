package com.magpie.android;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 自动签到队列（纯逻辑，无 Android 依赖，可用 javac harness 直接测）。
 *
 * <p>模型：每个供应商是一个独立的 provider id；多账号供应商下面
 * 每个账号的队列 id 是「providerId_账号」。打开壳子时把今天还没
 * 签到的账号按 providerId、账号顺序排成
 * 一条队列逐个顺序执行；超时/失败的先记录、放一边，循环到最后
 * 一个再回头对失败的继续执行，一遍又一遍，当天一直执行到成功
 * 为止。claimed/done/inactive/ineligible 是当天终局；核心账号的
 * captcha/action_required/own-app 要人处理，当天终局不硬撞，
 * 小浣熊例外——它的执行本身就是壳子滑块领取，领取失败/超时按
 * failed 一样进下一遍。已经成功签到的账号当天不再入队、永不
 * 重触发。
 */
final class CheckinQueue {

    private CheckinQueue() {
    }

    /** 本轮终局：签到了。 */
    static final int DONE = 1;
    /** 失败/超时：放一边，下一遍继续执行。 */
    static final int DEFER = 2;
    /** 当天终局：等用户处理或今天没活动，不再执行。 */
    static final int TERMINAL = 3;

    /** 队列 id：providerId_账号。 */
    static String queueId(String providerId, String identity) {
        return (providerId == null ? "" : providerId) + "_"
                + (identity == null ? "" : identity);
    }

    /** 一个待筛选的账号（驱动层从 quotas/state 组装）。 */
    static final class Candidate {
        String providerId;
        String identity;
        /** 核心签到归属（checkinBy，如 plugin:x / relay:x / trae / 空=workbuddy）。 */
        String by;
        /** 核心账号键（checkinKey），单账号签到接口用。 */
        String key;
        /** 小浣熊走壳子滑块领取，不走核心单账号接口。 */
        boolean raccoon;
        /** 豆包走壳子隐藏 WebView 点卡片，不走核心单账号接口
         *  （插件代签要无头浏览器，手机上起不来）。 */
        boolean doubao;
        boolean capable;
        boolean switchOn;
        boolean quotaFailed;
        /** 今天已有的 outcome，没有/不是今天为空串。 */
        String outcomeToday;
    }

    /** 队列里的一项。 */
    static final class Item {
        final String queueId;
        final String providerId;
        final String identity;
        final String by;
        final String key;
        final boolean raccoon;
        final boolean doubao;

        Item(Candidate c) {
            this.providerId = c.providerId;
            this.identity = c.identity;
            this.queueId = queueId(c.providerId, c.identity);
            this.by = c.by;
            this.key = c.key;
            this.raccoon = c.raccoon;
            this.doubao = c.doubao;
        }
    }

    /**
     * 筛选+排序：没签到能力、开关关着、额度读取失败、今天已经
     * 终局（claimed/done/inactive/ineligible，核心账号含
     * captcha/action_required/own-app）的不入队；按 queueId
     * 去重；按 providerId、再按账号身份排序，顺序执行。
     */
    static List<Item> plan(List<Candidate> candidates) {
        List<Item> out = new ArrayList<>();
        if (candidates == null) {
            return out;
        }
        Set<String> seen = new LinkedHashSet<>();
        for (Candidate c : candidates) {
            if (c == null || c.providerId == null
                    || c.providerId.isEmpty()
                    || c.identity == null || c.identity.isEmpty()) {
                continue;
            }
            if (!c.capable || !c.switchOn || c.quotaFailed) {
                continue;
            }
            String o = c.outcomeToday == null ? "" : c.outcomeToday;
            if ("claimed".equals(o) || "done".equals(o)
                    || "inactive".equals(o) || "ineligible".equals(o)) {
                continue;
            }
            // 核心账号要人处理的终局当天不再执行；小浣熊的
            // captcha 正是壳子滑块领取要解决的，照常入队。豆包
            // 同理照常入队（核心记的 captcha/失败正是壳子代签
            // 要解决的），但 action_required（cookie 失效/需
            // 手动登录）当天终局，手动补签入口还在。
            if ("action_required".equals(o) && !c.raccoon) {
                continue;
            }
            if (!c.raccoon && !c.doubao && ("captcha".equals(o)
                    || "own-app".equals(o))) {
                continue;
            }
            Item it = new Item(c);
            if (seen.add(it.queueId)) {
                out.add(it);
            }
        }
        Collections.sort(out, (a, b) -> {
            int p = a.providerId.compareTo(b.providerId);
            return p != 0 ? p : a.identity.compareTo(b.identity);
        });
        return out;
    }

    /** 一次执行结果怎么处置。空 outcome/未知当失败，进下一遍。 */
    static int classify(String outcome) {
        return classify(outcome, false);
    }

    /**
     * 小浣熊的 captcha/action_required/own-app 不是终局：
     * 壳子滑块领取就是执行本身，失败了下一遍继续领。
     */
    static int classify(String outcome, boolean raccoon) {
        return classify(outcome, raccoon, false);
    }

    /**
     * 豆包：captcha/own-app 不是终局（壳子代签就是执行本身），
     * action_required（cookie 失效/对不上账号）当天终局等手动。
     */
    static int classify(String outcome, boolean raccoon,
                        boolean doubao) {
        if (outcome == null) {
            return DEFER;
        }
        switch (outcome) {
            case "claimed":
            case "done":
                return DONE;
            case "captcha":
            case "own-app":
                return (raccoon || doubao) ? DEFER : TERMINAL;
            case "action_required":
                return raccoon ? DEFER : TERMINAL;
            case "inactive":
            case "ineligible":
                return TERMINAL;
            default:
                return DEFER;
        }
    }

    /**
     * 当天执行的顺序状态机：一遍按队列逐个走，失败的收集到
     * deferred，这一遍走完 deferred 成为下一遍，循环往复，
     * 当天一直执行到每个账号都终局（成功/无活动/要人处理）。
     * 驱动层每执行完一项 report outcome，再 next 取下一项，
     * 取到 null 当天结束。遍与遍之间驱动层重读状态，把已被
     * 核心循环签掉/开关关掉/额度失败的账号 drop 出队列。
     */
    static final class Run {
        private List<Item> pass;
        private int index;
        private int passNo = 1;
        private final List<Item> deferred = new ArrayList<>();
        private Item current;
        private final Map<String, String> finals =
                new LinkedHashMap<>();

        Run(List<Item> queue) {
            this.pass = queue == null
                    ? new ArrayList<Item>() : new ArrayList<>(queue);
        }

        /** 下一个要执行的账号；null = 当天全部终局。 */
        Item next() {
            if (index < pass.size()) {
                current = pass.get(index++);
                return current;
            }
            if (!deferred.isEmpty()) {
                pass = new ArrayList<>(deferred);
                deferred.clear();
                index = 0;
                passNo++;
                return next();
            }
            current = null;
            return null;
        }

        /** 当前项的执行结果。失败进下一遍，终局记 finals。 */
        void report(String outcome) {
            if (current == null) {
                return;
            }
            String o = outcome == null || outcome.isEmpty()
                    ? "failed" : outcome;
            if (classify(o, current.raccoon, current.doubao)
                    == DEFER) {
                deferred.add(current);
            } else {
                finals.put(current.queueId, o);
            }
            current = null;
        }

        /**
         * 把账号移出后续执行（核心循环已签/开关关/额度失败）。
         * outcome 记进 finals，不再出现在任何一遍里。
         */
        void drop(String queueId, String outcome) {
            deferred.removeIf(i -> i.queueId.equals(queueId));
            for (int i = index; i < pass.size(); i++) {
                if (pass.get(i).queueId.equals(queueId)) {
                    pass.remove(i);
                    break;
                }
            }
            finals.put(queueId, outcome);
        }

        /** 当前第几遍（从 1 起）。遍数变化时驱动层重读状态。 */
        int pass() {
            return passNo;
        }

        /** 还没终局的账号 id（本遍剩余 + 已置尾的）。 */
        List<String> remaining() {
            List<String> out = new ArrayList<>();
            for (int i = index; i < pass.size(); i++) {
                out.add(pass.get(i).queueId);
            }
            for (Item i : deferred) {
                out.add(i.queueId);
            }
            return out;
        }

        /** 中途新出现的账号加入下一遍；已终局/已在队列的不加。 */
        void add(Item item) {
            if (item == null || finals.containsKey(item.queueId)
                    || remaining().contains(item.queueId)
                    || (current != null
                            && current.queueId.equals(item.queueId))) {
                return;
            }
            deferred.add(item);
        }

        /** queueId → 当天最终 outcome。 */
        Map<String, String> finals() {
            return finals;
        }
    }
}
