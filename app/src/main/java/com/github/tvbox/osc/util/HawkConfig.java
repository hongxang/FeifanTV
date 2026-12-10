package com.github.tvbox.osc.util;

import com.orhanobut.hawk.Hawk;

/**
 * @author pj567
 * @date :2020/12/23
 * @description:
 */
public class HawkConfig {
    public static final String PUSH_TO_ADDR = "push_to_addr"; // 推送到地址的IP
    public static final String PUSH_TO_PORT = "push_to_port"; // 推送到地址的端口
    // URL Configurations
    public static final String API_URL = "api_url";
    public static final String API_HISTORY = "api_history";
    public static final String LIVE_URL = "live_url";
    public static final String LIVE_HISTORY = "live_history";
    public static final String EPG_URL = "epg_url";
    public static final String EPG_HISTORY = "epg_history";
    public static final String PROXY_SERVER = "proxy_server";
    // Settings
    public static final String DEBUG_OPEN = "debug_open";
    public static final String HOME_API = "home_api";
    public static final String HOME_REC = "home_rec";                    // 0 豆瓣 1 推荐 2 历史
    public static final String HOME_REC_STYLE = "home_rec_style";        // true=Grid, false=Line
    public static final String HOME_NUM = "home_num";                    // No. of History
    public static final String HOME_SHOW_SOURCE = "show_source";
    public static final String HOME_LOCALE = "language";                 // 0 中文 1 英文
    public static final String HOME_SEARCH_POSITION = "search_position"; // true=Up, false=Down
    public static final String HOME_MENU_POSITION = "menu_position";     // true=Up, false=Down
	public static final String HOME_DEFAULT_SHOW = "home_default_show";  //启动时直接进直播的开关
	public static final String LIVE_ENTRY_MODE = "live_entry_mode";      // 首页直播大窗：0=央视频WebView 1=电视直播(源方式) 2=IPTV福建电信(v2.1.140 起默认)
	// v2.1.167：首页直播大窗角标自定义（老洪）：显示开关 + 自定义文字（默认"菲凡TV"）
	public static final String LIVE_BADGE_TEXT = "live_badge_text";      // String，未设置="菲凡TV"，空串=隐藏

    // Player Settings
    public static final String SHOW_PREVIEW = "show_preview";
    public static final String IJK_CODEC = "ijk_codec";
    public static final String PLAY_TYPE = "play_type";     //0 系统 1 ijk 2 exo 10 MXPlayer
    public static final String PLAY_RENDER = "play_render"; //0 texture 2
    public static final String PLAY_SCALE = "play_scale";   //
    public static final String PLAY_TIME_STEP = "play_time_step";
    public static final String PIC_IN_PIC = "pic_in_pic";   // true = on, false = off
    public static final String VIDEO_PURIFY = "video_purify";
    public static final String IJK_CACHE_PLAY = "ijk_cache_play";

    public static final String EXO_RENDERER = "exo_renderer";
    public static final String EXO_RENDERER_MODE = "exo_renderer_mode";
    public static final String VOD_PLAYER_PREFERRED = "vod_player_preferred";


    // Other Settings
    public static final String DOH_URL = "doh_url";         // DNS
    public static final String DEFAULT_PARSE = "parse_default";
    public static final String PARSE_WEBVIEW = "parse_webview"; // true 系统 false xwalk
    public static final String SEARCH_VIEW = "search_view";     // 0 列表 1 缩略图
    public static final String SOURCES_FOR_SEARCH = "checked_sources_for_search";
    public static final String STORAGE_DRIVE_SORT = "storage_drive_sort";
    public static final String SUBTITLE_TEXT_SIZE = "subtitle_text_size";
    public static final String SUBTITLE_TEXT_STYLE = "subtitle_text_style";
    public static final String SUBTITLE_TIME_DELAY = "subtitle_time_delay";
    public static final String THEME_SELECT = "theme_select";
    public static final String BACKGROUND_PLAY_TYPE = "background_play_type";
    public static final String FAST_SEARCH_MODE = "fast_search_mode";
    public static final String SCREEN_DISPLAY = "screen_display";
    public static final String SEARCH_FILTER_KEY = "search_filter_key";

    // Live Settings
    public static final String LIVE_CHANNEL = "last_live_channel_name";
    public static final String LIVE_CHANNEL_GROUP = "last_live_channel_group_name";
    public static final String LIVE_CHANNEL_REVERSE = "live_channel_reverse";
    public static final String LIVE_CROSS_GROUP = "live_cross_group";
    public static final String LIVE_CONNECT_TIMEOUT = "live_connect_timeout";
    public static final String LIVE_SHOW_NET_SPEED = "live_show_net_speed";
    public static final String LIVE_SHOW_TIME = "live_show_time";
    public static final String LIVE_SKIP_PASSWORD = "live_skip_password";
    public static final String LIVE_PLAYER_TYPE = "live_player_type"; // 0 系统 1 ijk 2 exo

    // 自动搜源（老洪影视移植）
    public static final String DISCOVER_SITES = "discover_sites";                     // 搜到的可用源库
    public static final String DISCOVER_SUBS = "discover_subs";                      // 搜源订阅列表
    public static final String LAST_SOURCE_UPDATE_END = "last_source_update_end";    // 上次搜源完成时间戳
    public static final String AUTO_UPDATE_SOURCE_DAYS = "auto_update_source_days";   // 自动更新天数(0=关,默认3)
    public static final String SOURCE_UPDATE_LOG = "source_update_log";               // 更新日志(最多50条)
    public static final String DISCOVER_LIVES = "discover_lives";                    // 搜到的直播源库
    public static final String DISCOVER_LIVE_APPLIED = "discover_live_applied";      // 已应用的直播源url(避免重复设入LIVE_URL)
    public static final String LAST_VERSION_CODE = "discover_last_version_code";     // 上次搜源时的版本号(版本升级强制搜一次)
    public static final String HOME_API_USER_SET = "home_api_user_set";              // 用户是否手动选过首页源(手动选过则不被自动切换)
    public static final String AUTO_DISCOVER_ENABLE = "auto_discover_enable";        // 启动时是否自动搜源开关(v1.3.5起默认开)
    public static final String DISCOVER_AUTO_ON_MIGRATED = "discover_auto_on_migrated_v135"; // 存量设备一次性开启自动搜源的迁移标记
    public static final String USE_GUOVIN_LIVE = "use_guovin_live";                   // v1.4.4：是否使用内置Guovin高质量直播源（默认开）
    public static final String LIVE_SUB_URLS = "live_sub_urls";                       // v1.4.5：直播源m3u地址列表（用户可管理，默认Guovin三地址）

    // v2.1.142：学习/传输频道（家长后台 + 作业推送）——默认显示，后台可隐藏
    public static final String STUDY_CHANNEL_VISIBLE = "study_channel_visible";
    public static final String TRANSFER_CHANNEL_VISIBLE = "transfer_channel_visible";
    // v2.1.174（参考 Aerial/题了个题）：开机自动打开非凡TV + 定时清理黑名单后台
    public static final String STUDY_BOOT_LAUNCH = "study_boot_launch";        // true=开机后自动进非凡TV
    public static final String STUDY_BG_CLEAN = "study_bg_clean";              // true=定时清理黑名单后台
    // 家长后台密码（SHA-256）、登录令牌与失败锁定
    public static final String STUDY_PASSWORD_HASH = "study_password_hash";
    public static final String STUDY_TOKEN = "study_token";
    public static final String STUDY_FAILURES = "study_failures";
    public static final String STUDY_LOCK_UNTIL = "study_lock_until";
    // v2.1.143：应用内限时管控（TimeKeeper）
    public static final String STUDY_TIME_ENABLED = "study_time_enabled";
    public static final String STUDY_DAILY_LIMIT_MIN = "study_daily_limit_min";
    public static final String STUDY_TIME_DAY = "study_time_day";
    public static final String STUDY_TIME_REMAINING_MS = "study_time_remaining_ms";
    public static final String STUDY_TIME_LOCKED = "study_time_locked";
    // v2.1.145：短剧/红果频道后台可隐藏（默认显示）
    public static final String STUDY_DUANJU_VISIBLE = "study_duanju_visible";
    public static final String STUDY_HONGGUO_VISIBLE = "study_hongguo_visible";
    // v2.1.147（老洪指定）：抄作业不计时——学习频道/看图页前台时豁免扣观看时间（默认开）
    public static final String STUDY_HOMEWORK_EXEMPT = "study_homework_exempt";

    public static boolean isDebug() {
        return Hawk.get(DEBUG_OPEN, false);
    }
    public static boolean hotVodDelete;
}
