package com.magpie.android;

import android.content.Context;

/**
 * WorkBuddy 登录保活已停用：续期交给插件宿主（magpie 的插件宿主在
 * client.auth.lock 里串行刷新），壳不再读写 WorkBuddy 凭据，也不再
 * 调 refresh 接口。
 *
 * <p>停用原因：壳从 App 私有目录直接读 {@code plugin-auth.json} 去
 * refresh，是在插件那把锁之外做的；WorkBuddy 的 refresh token 轮换
 * 只能成功一次，两边同时刷新就会有一方拿到 invalid_grant，被插件记为
 * 登录失效（lapsed），账号显示掉线。壳启动后写回并重启网关的窗口也
 * 会让宿主内存里的旧 token 触发 401 判定。
 *
 * <p>保留空方法只是为了让启动流程的调用点不必改动；等插件侧修复了
 * 「宿主重启检查不先 refresh」后再评估是否恢复。
 */
final class WbKeepalive {

    private WbKeepalive() {
    }

    /** 已停用，不做任何事。 */
    static void maybeRun(Context ctx) {
    }
}
