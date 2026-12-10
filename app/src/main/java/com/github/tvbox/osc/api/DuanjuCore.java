package com.github.tvbox.osc.api;

// ═════════════════════════════════════════════════════════════════════
// v2.1.129：本文件整体替换为菲凡聚合在用版（聚合 v10146 双 so + v10148 进程门禁，
// 旧单核版 v2.1.83 系退役归档）。v2.1.131 起 TV 已挂 :hongguo 独立进程：
// core1（init/ntvReady/ntvRequest）仅 :hongguo 进程装载（红果三页）；
// 主进程装载 core2（init2/request2，配 libduanju_core2/bridge2.so）。
// v2.1.135：32 位包（v7a）单核适配——v7a 只带一套自编译全源核
// （libduanju_core.so + libduanju_bridge.so，guoapp --all-sources 构建，含红果
// 签名机+全部站源）：core1 语义不变；core2 在 32 位设备复用同一套 so（:hongguo
// 与主进程各自装载，Go runtime 跨进程物理隔离），request2 改走 ntvRequest 入口。
// v2.1.137：32 位红果回退纯 Java——自编译核基线 10 月（上游停更无法重编），红果
// 批量接口空应答（点剧播不了，列表也追不平聚合官方核）；core1 对 32 位判负，红果
// 四处路由自动回退 HongguoAppSource（C线 play-info，v2.1.130~134 真机形态）；
// core2（5 源）init2() 不受影响。

// ═════════════════════════════════════════════════════════════════════

import android.os.Build;
import android.text.TextUtils;

import org.json.JSONObject;

/**
 * 短剧之家 libduanju_core.so 桥接（v2.1.83 接入，v2.1.84 按定案契约校准；
 * v10145 so 升级 4.6.25-102：上游播放签名机全部进 core，红果源切 core 走新链，
 * 桥层 DuanjuRequest/DuanjuFree 导出与 cgo 哈希三版一致，bridge 零改动；
 * v10146 双 so：新增 core2 通道——duanju_core2=自编译全源旧核（官方新核非全源
 * 构建，不含黄豆/韩小圈/鬼片/剧果），bridge2 按各自 dlopen handle 隔离绑定）
 *
 * 短剧之家 TV v2.0.67 原生核心为 Go 编译 c-archive，导出两个 C ABI 符号：
 *   char* DuanjuRequest(const char* jsonRequest)  — JSON 请求进，JSON 应答出
 *   void   DuanjuFree(void* ptr)                  — 释放应答指针
 * 通过 jniLibs/arm64-v8a/libduanju_core.so + libduanju_bridge.so（运行时 dlsym 绑定）接入。
 *
 * FFI 契约（op_contract.md 定案：48 op = main 37 + 二进制独有 11）：
 *   - 分发键 = 顶层字段 "action"（v2.1.83 旧版误写 "operation"，已废除）
 *   - 进程内首个请求必须 initialize（directory=绝对路径），其余 op 均在就绪后调用
 *   - 信封：成功 {"ok":true,"data":...}；失败 {"ok":false,"error":...,"code"?...}
 *   - beginRead 组（catalog/categories/suggestions/recommendations/metadata/danmaku/
 *     preload/prepareHandoff）需 session + 全局严格递增 sequence（并发≤16、会话≤128）
 *   - resolve/cancelPlayback 只带 sequence；fallback 带 session+sequence（session=plan 会话）
 *   - plan.url 为 core 内置本地流代理地址（加密流在代理内解密），播放器直接播
 *   - 语义细节与调用范式见 DuanjuApi.java（对齐上游 core_bridge.dart）
 *   - 契约全文档：D:\AndroidDev\dzjz\op_contract.md
 *
 * 注意：arm64 走双核（core1 官方核 + core2 全源核）；v7a 走自编译单核
 * （v2.1.135：同一套 so 分进程装载；v2.1.137 起 core1 对 32 位判负，红果回退纯
 *  Java 官网链）。so 加载失败 = 对应通道判负，功能静默禁用。
 */
public final class DuanjuCore {

    private DuanjuCore() {
    }

    private static volatile int state = 0; // 0=未尝试 1=可用 -1=不可用
    private static String notReadyReason = "";

    // v10146 双 so：core2 = 自编译全源旧核（黄豆/韩小圈/鬼片/剧果等其余站源的引擎）
    private static volatile int state2 = 0;
    private static String notReadyReason2 = "";

    /** v2.1.168：当前进程实际加载的 ABI 是否 32 位（v7a core2 判负判据）。 */
    private static boolean is32BitAbi() {
        try {
            if (Build.VERSION.SDK_INT >= 23) {
                return !android.os.Process.is64Bit();
            }
            String[] abis = Build.SUPPORTED_64_BIT_ABIS;
            return abis == null || abis.length == 0;
        } catch (Throwable t) {
            String[] abis = Build.SUPPORTED_ABIS;
            return abis != null && abis.length > 0 && !abis[0].contains("64");
        }
    }

    /** 幂等初始化：加载双 so 并绑定。必须先于 request() 调用。
     *  v10148 红果独立进程：core1（官方新核，红果付费集签名机）仅 :hongguo 进程
     *  装载——主进程直接判负，双 Go runtime 物理隔离（v10146 符号互扰根治）。
     *  v2.1.168：废除 v2.1.137 的 32 位判负——上游 4.6.69-172 起发 v7a 官方核，
     *  红果 A线（core 引擎）在 32 位电视恢复。 */
    public static synchronized boolean init() {
        if (state != 0) return state == 1;
        if (!DuanjuProcess.isHongguo()) {
            state = -1;
            notReadyReason = "core1 disabled: non-hongguo process (v10148)";
            return false;
        }
        try {
            System.loadLibrary("duanju_core");
        } catch (Throwable t) {
            state = -1;
            notReadyReason = "duanju_core: " + t.getMessage();
            return false;
        }
        try {
            System.loadLibrary("duanju_bridge");
            if (!ntvReady()) {
                state = -1;
                notReadyReason = "bridge bind failed";
                return false;
            }
            state = 1;
            return true;
        } catch (Throwable t) {
            state = -1;
            notReadyReason = "bridge: " + t.getMessage();
            return false;
        }
    }

    /** v10146：core2 幂等初始化——加载 duanju_core2 + duanju_bridge2 并绑定。
     *  v10148 红果独立进程：core2（全源旧核）仅主进程装载（:hongguo 进程不装双核）。
     *  v2.1.168：v7a 双核物理不可行——bridge 内部 dlopen("libduanju_core.so") 写死
     *  单链接（arm64 bridge2 的 dlopen 目标才是 core2），v7a 从无 bridge2（137 备份
     *  实锤只有单核时代 bridge），复制件无法把 FFI 指到 core2；v7a 保持 137 传统：
     *  core2 判负（东梨/黄豆/韩小圈等小源走纯 Java 直连链，一直如此），
     *  core1（官方新核，仅 :hongguo 进程，红果专属）不受影响。 */
    public static synchronized boolean init2() {
        if (state2 != 0) return state2 == 1;
        if (DuanjuProcess.isHongguo()) {
            state2 = -1;
            notReadyReason2 = "core2 disabled: hongguo process (v10148)";
            return false;
        }
        // v2.1.168：v7a 无 bridge2（见方法头注）——判负走纯 Java 小源链（137 传统）
        if (is32BitAbi()) {
            state2 = -1;
            notReadyReason2 = "core2 disabled: v7a no bridge2 (v2.1.168)";
            return false;
        }
        try {
            System.loadLibrary("duanju_core2");
        } catch (Throwable t) {
            state2 = -1;
            notReadyReason2 = "duanju_core2: " + t.getMessage();
            return false;
        }
        try {
            System.loadLibrary("duanju_bridge2");
            if (!ntvReady2()) {
                state2 = -1;
                notReadyReason2 = "bridge2 bind failed";
                return false;
            }
            state2 = 1;
            return true;
        } catch (Throwable t) {
            state2 = -1;
            notReadyReason2 = "bridge2: " + t.getMessage();
            return false;
        }
    }

    /** v10146：core2 是否可用（黄豆/韩小圈/鬼片/剧果等其余站源的引擎）。 */
    public static boolean isReady2() {
        return state2 == 1 || init2();
    }

    /** v10146：core2 不可用原因（探针/诊断）。 */
    public static String notReadyReason2() {
        return notReadyReason2;
    }

    public static boolean isReady() {
        return state == 1 || init();
    }

    public static String notReadyReason() {
        return notReadyReason;
    }

    /**
     * 发起一次 core 请求（JSON in / JSON out）。
     * 同步且可能带网络 IO —— 调用方必须在子线程。
     */
    public static String request(String jsonRequest) {
        if (!init()) return null;
        try {
            return ntvRequest(jsonRequest);
        } catch (Throwable t) {
            try {
                JSONObject err = new JSONObject();
                err.put("ok", false);
                err.put("error", "jni: " + t.getMessage());
                return err.toString();
            } catch (Throwable ignored) {
                return null;
            }
        }
    }

    /** v10146：core2 请求（同步且可能带网络 IO —— 调用方必须在子线程）。
     *  v2.1.168：v7a 也拆独立 core2/bridge2 双 so，恒走原生 ntvRequest2 入口。 */
    public static String request2(String jsonRequest) {
        if (!init2()) return null;
        try {
            return ntvRequest2(jsonRequest);
        } catch (Throwable t) {
            try {
                JSONObject err = new JSONObject();
                err.put("ok", false);
                err.put("error", "jni2: " + t.getMessage());
                return err.toString();
            } catch (Throwable ignored) {
                return null;
            }
        }
    }

    /**
     * 快捷：构造带 action 的请求并返回应答 JSON（v2.1.84：分发键由 operation 修正为
     * action —— op_contract.md §2 定案；旧 "operation" 键 core 不识别，恒走 default）。
     */
    public static JSONObject requestOp(String action, JSONObject payload) {
        try {
            JSONObject req;
            if (payload != null) req = new JSONObject(payload.toString());
            else req = new JSONObject();
            if (!TextUtils.isEmpty(action)) req.put("action", action);
            String resp = request(req.toString());
            if (resp == null) return null;
            return new JSONObject(resp);
        } catch (Throwable t) {
            return null;
        }
    }

    /** v10146：core2 快捷 op（对齐 requestOp 范式；路由由 DuanjuApi 决定）。 */
    public static JSONObject requestOp2(String action, JSONObject payload) {
        try {
            JSONObject req;
            if (payload != null) req = new JSONObject(payload.toString());
            else req = new JSONObject();
            if (!TextUtils.isEmpty(action)) req.put("action", action);
            String resp = request2(req.toString());
            if (resp == null) return null;
            return new JSONObject(resp);
        } catch (Throwable t) {
            return null;
        }
    }

    private static native boolean ntvReady();

    private static native String ntvRequest(String req);

    private static native boolean ntvReady2();

    private static native String ntvRequest2(String req);
}
