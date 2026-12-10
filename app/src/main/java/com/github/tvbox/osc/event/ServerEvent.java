package com.github.tvbox.osc.event;

/**
 * @author pj567
 * @date :2021/1/5
 * @description:
 */
public class ServerEvent {
    public static final int SERVER_SUCCESS = 0;
    public static final int SERVER_CONNECTION = 1;
    public static final int SERVER_SEARCH = 2;
    // v2.1.157：短剧扫码录入（远程页「搜短剧」）——直达短剧页搜索，不进影视搜索链
    public static final int SERVER_DUANJU_SEARCH = 3;
    public int type;
    public Object obj;

    public ServerEvent(int type) {
        this.type = type;
    }

    public ServerEvent(int type, Object obj) {
        this.type = type;
        this.obj = obj;
    }
}