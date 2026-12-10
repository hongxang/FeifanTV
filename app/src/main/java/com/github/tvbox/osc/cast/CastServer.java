package com.github.tvbox.osc.cast;

import android.content.Context;
import android.net.wifi.WifiManager;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.Enumeration;

/**
 * ═════════════════════════════════════════════════════════════════════════
 * 非凡TV·DLNA 投屏接收端总管（v2.1.188）
 * ═════════════════════════════════════════════════════════════════════════
 *
 * 替代已卸载的 TCL 多屏互动（com.tcl.MultiScreenInteraction_TV，广告版）：
 * 手机 B站/腾讯/爱奇艺/快手等的「TV」按钮（DLNA/UPnP MediaRenderer）直接
 * 发现"非凡TV"。借鉴 LeanCast（github.com/addozhang/leancast，Apache-2.0）
 * 架构，Java 精简重写。
 *
 * 组件：SsdpAgent（发现）+ CastHttpServer（描述/SOAP/GENA）+ CastSession
 * （状态机）+ CastSubs（事件推送）+ CastPlayerPort（播放桥）。
 *
 * 启动：App 主进程 onCreate 后台线程 ensureStarted()；开机自启链保常驻。
 */
public final class CastServer implements SsdpAgent.Callbacks, CastHttpServer.Handler {

    public static final String FRIENDLY_NAME = "非凡TV";
    private static final int PREFERRED_PORT = 49152;
    private static final String TAG = "Cast";

    private static volatile CastServer sInstance;

    public static CastServer get() {
        if (sInstance == null) {
            synchronized (CastServer.class) {
                if (sInstance == null) sInstance = new CastServer();
            }
        }
        return sInstance;
    }

    private CastServer() {
    }

    private Context mApp;
    private WifiManager.MulticastLock mMulticastLock;
    private SsdpAgent mSsdp;
    private CastHttpServer mHttp;
    private CastSession mSession;
    private CastSubs mSubs;
    private volatile boolean mStarted;
    private volatile String mUuid = "";
    private volatile String mLanIp = "";
    private volatile int mPort;

    public CastSession session() {
        return mSession;
    }

    public boolean isStarted() {
        return mStarted;
    }

    public String serverToken() {
        return "Android/5.1 UPnP/1.0 FeifanTV-Cast/1.0";
    }

    /** 幂等启动（后台线程调用）。 */
    public synchronized void start(Context context) {
        if (mStarted) return;
        try {
            mApp = context.getApplicationContext();
        } catch (Throwable ignored) {
        }
        if (mApp == null) return;

        // UUID 持久化（Hawk；发送端缓存按 uuid 认设备，重启不变名）
        try {
            String saved = com.orhanobut.hawk.Hawk.get("cast_uuid", "");
            if (saved == null || saved.isEmpty()) {
                saved = "uuid:" + java.util.UUID.randomUUID();
                com.orhanobut.hawk.Hawk.put("cast_uuid", saved);
            }
            mUuid = saved;
        } catch (Throwable t) {
            mUuid = "uuid:" + Math.abs(System.currentTimeMillis());
        }

        mSubs = new CastSubs();
        mSession = new CastSession(new CastPlayerPort(mApp));
        updateLanIp();

        mHttp = new CastHttpServer(this);
        mPort = mHttp.start(PREFERRED_PORT);
        if (mPort <= 0) {
            com.github.tvbox.osc.base.App.trace(TAG + " http绑定失败(49152+随机均被占)");
            return;
        }

        // 状态变化：① GENA 推给手机 ② TRANSITIONING 拉起播放页
        mSession.addListener(state -> {
            try {
                if (mSubs != null) mSubs.publish("avt", CastSubs.lastChangeAvt(mSession));
            } catch (Throwable ignored) {
            }
        });

        acquireMulticastLock();
        mSsdp = new SsdpAgent(this);
        mSsdp.start();

        mStarted = true;
        com.github.tvbox.osc.base.App.trace(TAG + " 接收端就绪 name=" + FRIENDLY_NAME
                + " http=" + mLanIp + ":" + mPort + " " + mUuid);

        // 开机 Wi-Fi 迟到兜底：60s 内每 5s 重试一次 LAN IP（有了立刻 rebind SSDP）
        Thread t = new Thread(() -> {
            for (int i = 0; i < 12; i++) {
                try {
                    Thread.sleep(5000);
                } catch (InterruptedException e) {
                    return;
                }
                String before = mLanIp;
                if (updateLanIp() && !mLanIp.equals(before) && mSsdp != null) {
                    mSsdp.rebind();
                    com.github.tvbox.osc.base.App.trace(TAG + " LAN就绪重播 " + mLanIp);
                }
                if (!mLanIp.isEmpty()) return;
            }
        }, "fftv-cast-lanwait");
        t.setDaemon(true);
        t.start();
    }

    // ═══════════════ SsdpAgent.Callbacks ═══════════════

    @Override
    public String locationUrl() {
        String ip = mLanIp;
        if (ip == null || ip.isEmpty()) return null;
        return "http://" + ip + ":" + mPort + "/desc.xml";
    }

    @Override
    public String uuid() {
        return mUuid;
    }

    // ═══════════════ CastHttpServer.Handler ═══════════════

    @Override
    public String deviceXml() {
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\r\n" +
                "<root xmlns=\"urn:schemas-upnp-org:device-1-0\" xmlns:dlna=\"urn:schemas-dlna-org:device-1-0\">\r\n" +
                "  <specVersion><major>1</major><minor>0</minor></specVersion>\r\n" +
                "  <device>\r\n" +
                "    <deviceType>urn:schemas-upnp-org:device:MediaRenderer:1</deviceType>\r\n" +
                "    <friendlyName>" + FRIENDLY_NAME + "</friendlyName>\r\n" +
                "    <manufacturer>laohong</manufacturer>\r\n" +
                "    <manufacturerURL>https://github.com/laohong</manufacturerURL>\r\n" +
                "    <modelDescription>FeifanTV DLNA Renderer</modelDescription>\r\n" +
                "    <modelName>FeifanTV Cast</modelName>\r\n" +
                "    <modelNumber>1.0</modelNumber>\r\n" +
                "    <serialNumber>" + mUuid.replace("uuid:", "") + "</serialNumber>\r\n" +
                "    <UDN>" + mUuid + "</UDN>\r\n" +
                "    <dlna:X_DLNADOC>DMR-1.50</dlna:X_DLNADOC>\r\n" +
                "    <serviceList>\r\n" +
                "      <service>\r\n" +
                "        <serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType>\r\n" +
                "        <serviceId>urn:upnp-org:serviceId:AVTransport</serviceId>\r\n" +
                "        <SCPDURL>/scpd/avt.xml</SCPDURL>\r\n" +
                "        <controlURL>/ctl/avt</controlURL>\r\n" +
                "        <eventSubURL>/evt/avt</eventSubURL>\r\n" +
                "      </service>\r\n" +
                "      <service>\r\n" +
                "        <serviceType>urn:schemas-upnp-org:service:RenderingControl:1</serviceType>\r\n" +
                "        <serviceId>urn:upnp-org:serviceId:RenderingControl</serviceId>\r\n" +
                "        <SCPDURL>/scpd/rcs.xml</SCPDURL>\r\n" +
                "        <controlURL>/ctl/rcs</controlURL>\r\n" +
                "        <eventSubURL>/evt/rcs</eventSubURL>\r\n" +
                "      </service>\r\n" +
                "      <service>\r\n" +
                "        <serviceType>urn:schemas-upnp-org:service:ConnectionManager:1</serviceType>\r\n" +
                "        <serviceId>urn:upnp-org:serviceId:ConnectionManager</serviceId>\r\n" +
                "        <SCPDURL>/scpd/cmn.xml</SCPDURL>\r\n" +
                "        <controlURL>/ctl/cmn</controlURL>\r\n" +
                "        <eventSubURL>/evt/cmn</eventSubURL>\r\n" +
                "      </service>\r\n" +
                "    </serviceList>\r\n" +
                "    <presentationURL>/</presentationURL>\r\n" +
                "  </device>\r\n" +
                "</root>\r\n";
    }

    @Override
    public String scpdAvt() {
        // 标准模板（LeanCast 同款）；sendEvents=yes 的 stateVariable 只有
        // LastChange（事件全走 LastChange 单变量）。
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\r\n" +
                "<scpd xmlns=\"urn:schemas-upnp-org:service-1-0\">\r\n" +
                "  <specVersion><major>1</major><minor>0</minor></specVersion>\r\n" +
                "  <actionList>\r\n" +
                scpdAction("SetAVTransportURI",
                        scpdIn("InstanceID", "A_ARG_TYPE_InstanceID") + scpdIn("CurrentURI", "CurrentTrackURI")
                                + scpdIn("CurrentURIMetaData", "A_ARG_TYPE_AVTransportURIMetaData")) +
                scpdAction("Play", scpdIn("InstanceID", "A_ARG_TYPE_InstanceID") + scpdIn("Speed", "TransportPlaySpeed")) +
                scpdAction("Pause", scpdIn("InstanceID", "A_ARG_TYPE_InstanceID")) +
                scpdAction("Stop", scpdIn("InstanceID", "A_ARG_TYPE_InstanceID")) +
                scpdAction("Seek", scpdIn("InstanceID", "A_ARG_TYPE_InstanceID")
                        + scpdIn("Unit", "A_ARG_TYPE_SeekMode") + scpdIn("Target", "A_ARG_TYPE_SeekTarget")) +
                scpdAction("GetPositionInfo", scpdIn("InstanceID", "A_ARG_TYPE_InstanceID")
                        + scpdOut("Track", "CurrentTrack") + scpdOut("TrackDuration", "CurrentTrackDuration")
                        + scpdOut("TrackMetaData", "CurrentTrackMetaData") + scpdOut("TrackURI", "CurrentTrackURI")
                        + scpdOut("RelTime", "RelativeTimePosition") + scpdOut("AbsTime", "AbsoluteTimePosition")
                        + scpdOut("RelCount", "RelativeCounterPosition") + scpdOut("AbsCount", "AbsoluteCounterPosition")) +
                scpdAction("GetTransportInfo", scpdIn("InstanceID", "A_ARG_TYPE_InstanceID")
                        + scpdOut("CurrentTransportState", "TransportState")
                        + scpdOut("CurrentTransportStatus", "TransportStatus")
                        + scpdOut("CurrentSpeed", "TransportPlaySpeed")) +
                scpdAction("GetMediaInfo", scpdIn("InstanceID", "A_ARG_TYPE_InstanceID")
                        + scpdOut("NrTracks", "NumberOfTracks") + scpdOut("MediaDuration", "CurrentMediaDuration")
                        + scpdOut("CurrentURI", "CurrentTrackURI")
                        + scpdOut("CurrentURIMetaData", "A_ARG_TYPE_AVTransportURIMetaData")
                        + scpdOut("NextURI", "NextAVTransportURI") + scpdOut("NextURIMetaData", "NextAVTransportURIMetaData")
                        + scpdOut("PlayMedium", "PlaybackStorageMedium")
                        + scpdOut("RecordMedium", "RecordStorageMedium")
                        + scpdOut("WriteStatus", "RecordMediumWriteStatus")) +
                scpdAction("GetTransportSettings", scpdIn("InstanceID", "A_ARG_TYPE_InstanceID")
                        + scpdOut("PlayMode", "A_ARG_TYPE_PlayMode") + scpdOut("RecQualityMode", "A_ARG_TYPE_RecQualityMode")) +
                scpdAction("GetDeviceCapabilities", scpdIn("InstanceID", "A_ARG_TYPE_InstanceID")
                        + scpdOut("PlayMedia", "A_ARG_TYPE_PlayMedia") + scpdOut("RecMedia", "A_ARG_TYPE_RecMedia")
                        + scpdOut("RecQualityModes", "A_ARG_TYPE_RecQualityModes")) +
                scpdAction("GetCurrentTransportActions", scpdIn("InstanceID", "A_ARG_TYPE_InstanceID")
                        + scpdOut("Actions", "CurrentTransportActions")) +
                "  </actionList>\r\n" +
                "  <serviceStateTable>\r\n" +
                "    <stateVariable sendEvents=\"yes\"><name>LastChange</name><dataType>string</dataType></stateVariable>\r\n" +
                "    <stateVariable sendEvents=\"yes\"><name>TransportState</name><dataType>string</dataType>\r\n" +
                "      <allowedValueList><allowedValue>STOPPED</allowedValue><allowedValue>PLAYING</allowedValue>" +
                "<allowedValue>PAUSED_PLAYBACK</allowedValue><allowedValue>TRANSITIONING</allowedValue>" +
                "<allowedValue>NO_MEDIA_PRESENT</allowedValue></allowedValueList></stateVariable>\r\n" +
                "    <stateVariable sendEvents=\"no\"><name>TransportPlaySpeed</name><dataType>string</dataType></stateVariable>\r\n" +
                "    <stateVariable sendEvents=\"yes\"><name>CurrentTrackURI</name><dataType>string</dataType></stateVariable>\r\n" +
                "    <stateVariable sendEvents=\"no\"><name>CurrentTrackDuration</name><dataType>string</dataType></stateVariable>\r\n" +
                "    <stateVariable sendEvents=\"no\"><name>CurrentTrackMetaData</name><dataType>string</dataType></stateVariable>\r\n" +
                "    <stateVariable sendEvents=\"no\"><name>A_ARG_TYPE_InstanceID</name><dataType>ui4</dataType></stateVariable>\r\n" +
                "    <stateVariable sendEvents=\"no\"><name>A_ARG_TYPE_SeekMode</name><dataType>string</dataType>\r\n" +
                "      <allowedValueList><allowedValue>TRACK_NR</allowedValue><allowedValue>ABS_TIME</allowedValue>" +
                "<allowedValue>REL_TIME</allowedValue></allowedValueList></stateVariable>\r\n" +
                "    <stateVariable sendEvents=\"no\"><name>A_ARG_TYPE_SeekTarget</name><dataType>string</dataType></stateVariable>\r\n" +
                "    <stateVariable sendEvents=\"no\"><name>A_ARG_TYPE_AVTransportURIMetaData</name><dataType>string</dataType></stateVariable>\r\n" +
                "    <stateVariable sendEvents=\"no\"><name>A_ARG_TYPE_PlayMode</name><dataType>string</dataType>" +
                "<allowedValueList><allowedValue>NORMAL</allowedValue></allowedValueList></stateVariable>\r\n" +
                "    <stateVariable sendEvents=\"no\"><name>A_ARG_TYPE_RecQualityMode</name><dataType>string</dataType></stateVariable>\r\n" +
                "    <stateVariable sendEvents=\"no\"><name>A_ARG_TYPE_PlayMedia</name><dataType>string</dataType>" +
                "<allowedValueList><allowedValue>NONE</allowedValue><allowedValue>NETWORK</allowedValue></allowedValueList></stateVariable>\r\n" +
                "    <stateVariable sendEvents=\"no\"><name>A_ARG_TYPE_RecMedia</name><dataType>string</dataType></stateVariable>\r\n" +
                "    <stateVariable sendEvents=\"no\"><name>A_ARG_TYPE_RecQualityModes</name><dataType>string</dataType></stateVariable>\r\n" +
                "    <stateVariable sendEvents=\"no\"><name>CurrentTrack</name><dataType>ui4</dataType></stateVariable>\r\n" +
                "    <stateVariable sendEvents=\"no\"><name>NumberOfTracks</name><dataType>ui4</dataType></stateVariable>\r\n" +
                "  </serviceStateTable>\r\n" +
                "</scpd>\r\n";
    }

    @Override
    public String scpdRcs() {
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\r\n" +
                "<scpd xmlns=\"urn:schemas-upnp-org:service-1-0\">\r\n" +
                "  <specVersion><major>1</major><minor>0</minor></specVersion>\r\n" +
                "  <actionList>\r\n" +
                scpdAction("SetVolume", scpdIn("InstanceID", "A_ARG_TYPE_InstanceID")
                        + scpdIn("Channel", "A_ARG_TYPE_Channel") + scpdIn("DesiredVolume", "Volume")) +
                scpdAction("GetVolume", scpdIn("InstanceID", "A_ARG_TYPE_InstanceID")
                        + scpdIn("Channel", "A_ARG_TYPE_Channel") + scpdOut("CurrentVolume", "Volume")) +
                scpdAction("SetMute", scpdIn("InstanceID", "A_ARG_TYPE_InstanceID")
                        + scpdIn("Channel", "A_ARG_TYPE_Channel") + scpdIn("DesiredMute", "Mute")) +
                scpdAction("GetMute", scpdIn("InstanceID", "A_ARG_TYPE_InstanceID")
                        + scpdIn("Channel", "A_ARG_TYPE_Channel") + scpdOut("CurrentMute", "Mute")) +
                scpdAction("ListPresets", scpdIn("InstanceID", "A_ARG_TYPE_InstanceID")
                        + scpdOut("CurrentPresetNameList", "PresetNameList")) +
                scpdAction("SelectPreset", scpdIn("InstanceID", "A_ARG_TYPE_InstanceID")
                        + scpdIn("PresetName", "A_ARG_TYPE_PresetName")) +
                "  </actionList>\r\n" +
                "  <serviceStateTable>\r\n" +
                "    <stateVariable sendEvents=\"yes\"><name>LastChange</name><dataType>string</dataType></stateVariable>\r\n" +
                "    <stateVariable sendEvents=\"yes\"><name>Volume</name><dataType>ui2</dataType>\r\n" +
                "      <allowedValueRange><minimum>0</minimum><maximum>100</maximum><step>1</step></allowedValueRange>\r\n" +
                "    </stateVariable>\r\n" +
                "    <stateVariable sendEvents=\"yes\"><name>Mute</name><dataType>boolean</dataType></stateVariable>\r\n" +
                "    <stateVariable sendEvents=\"no\"><name>A_ARG_TYPE_InstanceID</name><dataType>ui4</dataType></stateVariable>\r\n" +
                "    <stateVariable sendEvents=\"no\"><name>A_ARG_TYPE_Channel</name><dataType>string</dataType>\r\n" +
                "      <allowedValueList><allowedValue>Master</allowedValue></allowedValueList></stateVariable>\r\n" +
                "    <stateVariable sendEvents=\"no\"><name>PresetNameList</name><dataType>string</dataType></stateVariable>\r\n" +
                "    <stateVariable sendEvents=\"no\"><name>A_ARG_TYPE_PresetName</name><dataType>string</dataType>" +
                "<allowedValueList><allowedValue>FactoryDefaults</allowedValue></allowedValueList></stateVariable>\r\n" +
                "  </serviceStateTable>\r\n" +
                "</scpd>\r\n";
    }

    @Override
    public String scpdCmn() {
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\r\n" +
                "<scpd xmlns=\"urn:schemas-upnp-org:service-1-0\">\r\n" +
                "  <specVersion><major>1</major><minor>0</minor></specVersion>\r\n" +
                "  <actionList>\r\n" +
                scpdAction("GetProtocolInfo", scpdOut("Source", "SourceProtocolInfo")
                        + scpdOut("Sink", "SinkProtocolInfo")) +
                scpdAction("GetCurrentConnectionIDs", scpdOut("ConnectionIDs", "CurrentConnectionIDs")) +
                "  </actionList>\r\n" +
                "  <serviceStateTable>\r\n" +
                "    <stateVariable sendEvents=\"yes\"><name>SourceProtocolInfo</name><dataType>string</dataType></stateVariable>\r\n" +
                "    <stateVariable sendEvents=\"yes\"><name>SinkProtocolInfo</name><dataType>string</dataType></stateVariable>\r\n" +
                "    <stateVariable sendEvents=\"yes\"><name>CurrentConnectionIDs</name><dataType>string</dataType></stateVariable>\r\n" +
                "    <stateVariable sendEvents=\"no\"><name>A_ARG_TYPE_InstanceID</name><dataType>ui4</dataType></stateVariable>\r\n" +
                "  </serviceStateTable>\r\n" +
                "</scpd>\r\n";
    }

    private static String scpdAction(String name, String args) {
        return "    <action><name>" + name + "</name><argumentList>" + args + "</argumentList></action>\r\n";
    }

    private static String scpdIn(String arg, String var) {
        return "<argument><name>" + arg + "</name><direction>in</direction><relatedStateVariable>"
                + var + "</relatedStateVariable></argument>";
    }

    private static String scpdOut(String arg, String var) {
        return "<argument><name>" + arg + "</name><direction>out</direction><relatedStateVariable>"
                + var + "</relatedStateVariable></argument>";
    }

    // ═══════════════ SOAP 路由 ═══════════════

    @Override
    public String onControl(String serviceSeg, String soapActionHeader, String soapBody, String senderHost) {
        CastSoap.Request req = CastSoap.parse(soapActionHeader, soapBody);
        if (req == null) {
            com.github.tvbox.osc.base.App.trace(TAG + " soap不可解析 seg=" + serviceSeg);
            return CastSoap.fault(402, "Invalid Args");
        }
        // 路径段与 SOAPACTION URN 不一致时以头为准（宽容发送端）
        boolean isAvt = CastSoap.URN_AVT.equals(req.serviceUrn);
        boolean isRcs = CastSoap.URN_RCS.equals(req.serviceUrn);
        boolean isCm = CastSoap.URN_CM.equals(req.serviceUrn);
        try {
            if (isAvt) return routeAvt(req, senderHost);
            if (isRcs) return routeRcs(req);
            if (isCm) return routeCm(req);
        } catch (Throwable t) {
            com.github.tvbox.osc.base.App.trace(TAG + " soap异常 " + req.action + ": " + t);
            return CastSoap.fault(501, "Action Failed");
        }
        return null;
    }

    private String routeAvt(CastSoap.Request req, String senderHost) {
        CastSession s = mSession;
        String action = req.action;
        switch (action) {
            case "SetAVTransportURI": {
                String uri = req.arg("CurrentURI");
                String meta = req.arg("CurrentURIMetaData");
                com.github.tvbox.osc.base.App.trace(TAG + " SetURI host=" + senderHost + " url="
                        + (uri == null ? "" : uri.substring(0, Math.min(80, uri.length()))));
                s.setUri(uri, meta, senderHost);
                // 国内发送端（B站等）设完 URI 不发 Play 只轮询状态——自动起播
                if (s.currentUri() != null) s.play();
                return CastSoap.empty(action, CastSoap.URN_AVT);
            }
            case "Play":
                s.play();
                return CastSoap.empty(action, CastSoap.URN_AVT);
            case "Pause":
                s.pause();
                return CastSoap.empty(action, CastSoap.URN_AVT);
            case "Stop":
                s.stop();
                return CastSoap.empty(action, CastSoap.URN_AVT);
            case "Seek": {
                String unit = req.arg("Unit");
                String target = req.arg("Target");
                if ("REL_TIME".equals(unit) || "ABS_TIME".equals(unit)) {
                    long ms = CastSoap.parseHms(target);
                    if (ms >= 0) s.seekTo(ms);
                }
                return CastSoap.empty(action, CastSoap.URN_AVT);
            }
            case "GetPositionInfo":
                return CastSoap.getPositionInfo(
                        s.currentUri() != null ? 1 : 0,
                        s.positionMs(), s.durationMs(),
                        s.currentMetaData(), s.currentUri());
            case "GetTransportInfo":
                return CastSoap.getTransportInfo(s.state());
            case "GetMediaInfo":
                return CastSoap.getMediaInfo(
                        s.currentUri() != null ? 1 : 0,
                        s.durationMs(), s.currentUri(), s.currentMetaData());
            case "GetTransportSettings":
                return CastSoap.getTransportSettings();
            case "GetDeviceCapabilities":
                return CastSoap.getDeviceCapabilities();
            case "GetCurrentTransportActions": {
                String state = s.state();
                if (CastSession.S_PLAYING.equals(state)) return CastSoap.getCurrentTransportActions("Play,Pause,Stop,Seek");
                if (CastSession.S_PAUSED.equals(state)) return CastSoap.getCurrentTransportActions("Play,Stop,Seek");
                if (CastSession.S_STOPPED.equals(state)) return CastSoap.getCurrentTransportActions("Play,Seek");
                return CastSoap.getCurrentTransportActions("Play");
            }
            default:
                com.github.tvbox.osc.base.App.trace(TAG + " avt未知动作 " + action);
                return null;
        }
    }

    private String routeRcs(CastSoap.Request req) {
        String action = req.action;
        String channel = req.arg("Channel");
        boolean master = channel.isEmpty() || "Master".equalsIgnoreCase(channel);
        switch (action) {
            case "SetVolume": {
                if (master) {
                    try {
                        int vol = Integer.parseInt(req.arg("DesiredVolume"));
                        mSession.setVolume(vol);
                        CastPlayerPort.applyVolume(mApp, vol);
                        if (mSubs != null) mSubs.publish("rcs", CastSubs.lastChangeRcs(vol, mSession.muted()));
                    } catch (Throwable ignored) {
                    }
                }
                return CastSoap.empty(action, CastSoap.URN_RCS);
            }
            case "GetVolume":
                return CastSoap.getVolume(CastPlayerPort.currentVolumePercent(mApp));
            case "SetMute": {
                if (master) {
                    String v = req.arg("DesiredMute").toLowerCase();
                    boolean mute = "1".equals(v) || "true".equals(v) || "yes".equals(v);
                    mSession.setMute(mute);
                    CastPlayerPort.applyMute(mApp, mute);
                    if (mSubs != null) mSubs.publish("rcs", CastSubs.lastChangeRcs(mSession.volume(), mute));
                }
                return CastSoap.empty(action, CastSoap.URN_RCS);
            }
            case "GetMute":
                return CastSoap.getMute(false);
            case "ListPresets":
                return CastSoap.listPresets();
            case "SelectPreset":
                return CastSoap.empty(action, CastSoap.URN_RCS);
            default:
                return null;
        }
    }

    private String routeCm(CastSoap.Request req) {
        switch (req.action) {
            case "GetProtocolInfo":
                return CastSoap.getProtocolInfo();
            case "GetCurrentConnectionIDs":
                return CastSoap.getCurrentConnectionIDs();
            case "GetCurrentConnectionInfo":
                return CastSoap.getCurrentConnectionInfo();
            default:
                return null;
        }
    }

    // ═══════════════ GENA ═══════════════

    @Override
    public String onSubscribe(String serviceSeg, String callbackHeader, String timeoutHeader) {
        String svc = "avt".equals(serviceSeg) ? "avt" : "rcs".equals(serviceSeg) ? "rcs" : null;
        if (svc == null) return null;
        int timeout = CastSubs.parseTimeout(timeoutHeader);
        String cb = CastSubs.parseCallback(callbackHeader);
        if (cb == null) return null;   // 新订阅必须有 CALLBACK 头（续订走 onRenew）
        String sid = mSubs.subscribe(svc, cb, timeout);
        com.github.tvbox.osc.base.App.trace(TAG + " 订阅 svc=" + svc + " sid=" + sid);
        // 订阅成功后推首事件（SEQ 0）——发送端据此刷新状态栏
        final String sidF = sid;
        final String svcF = svc;
        Thread t = new Thread(() -> {
            try {
                Thread.sleep(120);
            } catch (InterruptedException ignored) {
            }
            String body = "rcs".equals(svcF)
                    ? CastSubs.lastChangeRcs(mSession.volume(), false)
                    : CastSubs.lastChangeAvt(mSession);
            mSubs.publishInitial(sidF, body);
        }, "fftv-gena-init");
        t.setDaemon(true);
        t.start();
        return sid;
    }

    @Override
    public boolean onRenew(String sid, String timeoutHeader) {
        return mSubs.renew(sid, CastSubs.parseTimeout(timeoutHeader));
    }

    @Override
    public boolean onUnsubscribe(String sid) {
        return mSubs.unsubscribe(sid);
    }

    // ═══════════════ 网络 ═══════════════

    /** 更新 LAN IPv4（无线/有线均可）。有变化返回 true。 */
    private boolean updateLanIp() {
        String ip = "";
        try {
            Enumeration<NetworkInterface> nis = NetworkInterface.getNetworkInterfaces();
            while (nis.hasMoreElements()) {
                NetworkInterface ni = nis.nextElement();
                if (!ni.isUp() || ni.isLoopback() || ni.isPointToPoint()) continue;
                String name = ni.getName() == null ? "" : ni.getName();
                if (name.contains("docker") || name.contains("vbox") || name.contains("rmnet")) continue;
                Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress a = addrs.nextElement();
                    if (a instanceof Inet4Address && !a.isLoopbackAddress() && a.isSiteLocalAddress()) {
                        ip = a.getHostAddress();
                        break;
                    }
                }
                if (!ip.isEmpty()) break;
            }
        } catch (Throwable ignored) {
        }
        boolean changed = !ip.equals(mLanIp);
        mLanIp = ip;
        return changed;
    }

    /** 组播锁：不做的话 Wi-Fi 芯片驱动直接过滤组播包（M-SEARCH 收不到）。 */
    private void acquireMulticastLock() {
        try {
            if (mMulticastLock != null && mMulticastLock.isHeld()) return;
            WifiManager wifi = (WifiManager) mApp.getApplicationContext()
                    .getSystemService(Context.WIFI_SERVICE);
            if (wifi == null) return;
            mMulticastLock = wifi.createMulticastLock("fftv-cast");
            mMulticastLock.setReferenceCounted(false);
            mMulticastLock.acquire();
        } catch (Throwable t) {
            com.github.tvbox.osc.base.App.trace(TAG + " 组播锁失败: " + t);
        }
    }
}
