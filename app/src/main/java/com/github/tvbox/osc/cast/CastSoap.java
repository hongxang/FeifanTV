package com.github.tvbox.osc.cast;

import java.io.StringReader;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * v2.1.188：SOAP 1.1 控制报文解析/响应（借鉴 LeanCast SoapParser/SoapResponses，
 * Apache-2.0，Java 重写）。Android 自带 XmlPullParser，零新依赖。
 *
 * 解析容错：SOAPACTION 头路由优先（AVT/RCS/CM + Action），body 兜底；
 * CurrentURIMetaData 里嵌未转义 XML 时逐子元素重新序列化。
 */
public final class CastSoap {

    private CastSoap() {
    }

    public static final String URN_AVT = "urn:schemas-upnp-org:service:AVTransport:1";
    public static final String URN_RCS = "urn:schemas-upnp-org:service:RenderingControl:1";
    public static final String URN_CM = "urn:schemas-upnp-org:service:ConnectionManager:1";

    /** 解析后的 SOAP 请求。 */
    public static final class Request {
        public final String serviceUrn;   // AVT/RCS/CM
        public final String action;
        public final Map<String, String> args;

        Request(String serviceUrn, String action, Map<String, String> args) {
            this.serviceUrn = serviceUrn;
            this.action = action;
            this.args = args;
        }

        public String arg(String name) {
            String v = args.get(name);
            return v == null ? "" : v.trim();
        }
    }

    /** 解析 SOAPACTION 头 + body；两者均不可路由返回 null。 */
    public static Request parse(String soapActionHeader, String body) {
        String headerUrn = null, headerAction = null;
        if (soapActionHeader != null) {
            String cleaned = soapActionHeader.trim();
            if (cleaned.startsWith("\"") && cleaned.endsWith("\"") && cleaned.length() >= 2) {
                cleaned = cleaned.substring(1, cleaned.length() - 1);
            }
            int idx = cleaned.lastIndexOf('#');
            if (idx > 0) {
                candidate:
                {
                    String urn = cleaned.substring(0, idx).trim();
                    String act = cleaned.substring(idx + 1).trim();
                    if (isKnownUrn(urn) && !act.isEmpty()) {
                        headerUrn = urn;
                        headerAction = act;
                    }
                    break candidate;
                }
            }
        }
        Map<String, String> args = new LinkedHashMap<>();
        String bodyUrn = null, bodyAction = null;
        if (body != null && !body.trim().isEmpty()) {
            try {
                org.xmlpull.v1.XmlPullParser p = newPullParser(body);
                boolean inBody = false;
                int actionDepth = -1;
                while (p.next() != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
                    int evt = p.getEventType();
                    String name = p.getName();
                    if (name == null) continue;
                    if (evt == org.xmlpull.v1.XmlPullParser.START_TAG && "Body".equals(name)) {
                        inBody = true;
                    } else if (evt == org.xmlpull.v1.XmlPullParser.END_TAG && "Body".equals(name)) {
                        break;
                    } else if (inBody && evt == org.xmlpull.v1.XmlPullParser.START_TAG && bodyAction == null) {
                        bodyAction = lastName(name);
                        String ns = p.getNamespace();
                        if (isKnownUrn(ns)) bodyUrn = ns;
                        actionDepth = p.getDepth();
                    } else if (inBody && evt == org.xmlpull.v1.XmlPullParser.START_TAG
                            && bodyAction != null && p.getDepth() == actionDepth + 1) {
                        args.put(lastName(name), captureText(p));
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        if (headerUrn != null) return new Request(headerUrn, headerAction, args);
        if (bodyUrn != null && bodyAction != null) return new Request(bodyUrn, bodyAction, args);
        return null;
    }

    private static boolean isKnownUrn(String urn) {
        return URN_AVT.equals(urn) || URN_RCS.equals(urn) || URN_CM.equals(urn);
    }

    private static String lastName(String raw) {
        int i = raw.lastIndexOf(':');
        return i >= 0 ? raw.substring(i + 1) : raw;
    }

    /** 捕获参数文本；容忍内嵌未转义 XML（逐子元素重序列化）。 */
    private static String captureText(org.xmlpull.v1.XmlPullParser p) throws Exception {
        int depth = p.getDepth();
        StringBuilder out = new StringBuilder();
        while (p.next() != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
            int evt = p.getEventType();
            if (evt == org.xmlpull.v1.XmlPullParser.TEXT) {
                String text = p.getText();
                if (p.getDepth() > depth) out.append(escape(text));
                else out.append(text == null ? "" : text);
            } else if (evt == org.xmlpull.v1.XmlPullParser.START_TAG) {
                out.append('<').append(p.getName());
                for (int i = 0; i < p.getAttributeCount(); i++) {
                    out.append(' ').append(p.getAttributeName(i))
                            .append("=\"").append(escape(p.getAttributeValue(i))).append('"');
                }
                out.append('>');
            } else if (evt == org.xmlpull.v1.XmlPullParser.END_TAG) {
                if (p.getDepth() == depth) return out.toString();
                out.append("</").append(p.getName()).append('>');
            }
        }
        return out.toString();
    }

    /** DIDL-Lite 元数据里提取 dc:title（手机 App 传的剧名）。 */
    public static String extractTitle(String didl) {
        if (didl == null || didl.trim().isEmpty()) return null;
        try {
            org.xmlpull.v1.XmlPullParser p = newPullParser(didl);
            while (p.next() != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
                if (p.getEventType() == org.xmlpull.v1.XmlPullParser.START_TAG) {
                    String raw = p.getName();
                    String ns = p.getNamespace();
                    boolean nameOk = "title".equals(raw) || raw.endsWith(":title");
                    boolean nsOk = ns == null || ns.isEmpty() || ns.startsWith("http://purl.org/dc/");
                    if (nameOk && nsOk) {
                        String text = p.nextText();
                        if (text != null && !text.trim().isEmpty()) return text.trim();
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static org.xmlpull.v1.XmlPullParser newPullParser(String xml) throws Exception {
        org.xmlpull.v1.XmlPullParserFactory f = org.xmlpull.v1.XmlPullParserFactory.newInstance();
        org.xmlpull.v1.XmlPullParser p = f.newPullParser();
        p.setFeature(org.xmlpull.v1.XmlPullParser.FEATURE_PROCESS_NAMESPACES, true);
        p.setInput(new StringReader(xml));
        return p;
    }

    // ═══════════════════════ 响应模板 ═══════════════════════

    private static final String CRLF = "\r\n";
    private static final String ENC_STYLE = "http://schemas.xmlsoap.org/soap/encoding/";

    private static String envelope(String inner) {
        return "<?xml version=\"1.0\" encoding=\"utf-8\"?>" + CRLF +
                "<SOAP-ENV:Envelope xmlns:SOAP-ENV=\"http://schemas.xmlsoap.org/soap/envelope/\" " +
                "xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" s:encodingStyle=\"" + ENC_STYLE + "\">" + CRLF +
                "<SOAP-ENV:Body>" + CRLF +
                inner.trim() + CRLF +
                "</SOAP-ENV:Body>" + CRLF +
                "</SOAP-ENV:Envelope>";
    }

    /** 空响应（Play/Pause/Stop/SetAVTransportURI 等无出参动作）。 */
    public static String empty(String action, String serviceUrn) {
        return envelope("<u:" + action + "Response xmlns:u=\"" + serviceUrn + "\"></u:" + action + "Response>");
    }

    /** UPnP 错误（401 Invalid Action 等）。 */
    public static String fault(int code, String description) {
        return envelope("<SOAP-ENV:Fault>" +
                "<faultcode>SOAP-ENV:Client</faultcode>" +
                "<faultstring>UPnPError</faultstring>" +
                "<detail><UPnPError xmlns=\"urn:schemas-upnp-org:control-1-0\">" +
                "<errorCode>" + code + "</errorCode>" +
                "<errorDescription>" + escape(description) + "</errorDescription>" +
                "</UPnPError></detail></SOAP-ENV:Fault>");
    }

    public static String getPositionInfo(int track, long relMs, long durMs,
                                         String metaData, String uri) {
        String rel = renderHms(relMs);
        return envelope("<u:GetPositionInfoResponse xmlns:u=\"" + URN_AVT + "\">" +
                "<Track>" + track + "</Track>" +
                "<TrackDuration>" + renderHms(durMs) + "</TrackDuration>" +
                "<TrackMetaData>" + escape(metaData) + "</TrackMetaData>" +
                "<TrackURI>" + escape(uri) + "</TrackURI>" +
                "<RelTime>" + rel + "</RelTime>" +
                "<AbsTime>" + rel + "</AbsTime>" +
                "<RelCount>2147483647</RelCount>" +
                "<AbsCount>2147483647</AbsCount>" +
                "</u:GetPositionInfoResponse>");
    }

    public static String getTransportInfo(String state) {
        return envelope("<u:GetTransportInfoResponse xmlns:u=\"" + URN_AVT + "\">" +
                "<CurrentTransportState>" + state + "</CurrentTransportState>" +
                "<CurrentTransportStatus>OK</CurrentTransportStatus>" +
                "<CurrentSpeed>1</CurrentSpeed>" +
                "</u:GetTransportInfoResponse>");
    }

    public static String getMediaInfo(int nrTracks, long durMs, String uri, String metaData) {
        return envelope("<u:GetMediaInfoResponse xmlns:u=\"" + URN_AVT + "\">" +
                "<NrTracks>" + nrTracks + "</NrTracks>" +
                "<MediaDuration>" + renderHms(durMs) + "</MediaDuration>" +
                "<CurrentURI>" + escape(uri) + "</CurrentURI>" +
                "<CurrentURIMetaData>" + escape(metaData) + "</CurrentURIMetaData>" +
                "<NextURI></NextURI><NextURIMetaData></NextURIMetaData>" +
                "<PlayMedium>NETWORK</PlayMedium>" +
                "<RecordMedium>NOT_IMPLEMENTED</RecordMedium>" +
                "<WriteStatus>NOT_IMPLEMENTED</WriteStatus>" +
                "</u:GetMediaInfoResponse>");
    }

    public static String getTransportSettings() {
        return envelope("<u:GetTransportSettingsResponse xmlns:u=\"" + URN_AVT + "\">" +
                "<PlayMode>NORMAL</PlayMode>" +
                "<RecQualityMode>NOT_IMPLEMENTED</RecQualityMode>" +
                "</u:GetTransportSettingsResponse>");
    }

    public static String getDeviceCapabilities() {
        return envelope("<u:GetDeviceCapabilitiesResponse xmlns:u=\"" + URN_AVT + "\">" +
                "<PlayMedia>NETWORK,NONE</PlayMedia>" +
                "<RecMedia>NOT_IMPLEMENTED</RecMedia>" +
                "<RecQualityModes>NOT_IMPLEMENTED</RecQualityModes>" +
                "</u:GetDeviceCapabilitiesResponse>");
    }

    public static String getCurrentTransportActions(String actions) {
        return envelope("<u:GetCurrentTransportActionsResponse xmlns:u=\"" + URN_AVT + "\">" +
                "<Actions>" + escape(actions) + "</Actions>" +
                "</u:GetCurrentTransportActionsResponse>");
    }

    public static String getVolume(int currentVolume) {
        return envelope("<u:GetVolumeResponse xmlns:u=\"" + URN_RCS + "\">" +
                "<CurrentVolume>" + currentVolume + "</CurrentVolume>" +
                "</u:GetVolumeResponse>");
    }

    public static String getMute(boolean muted) {
        return envelope("<u:GetMuteResponse xmlns:u=\"" + URN_RCS + "\">" +
                "<CurrentMute>" + (muted ? 1 : 0) + "</CurrentMute>" +
                "</u:GetMuteResponse>");
    }

    public static String listPresets() {
        return envelope("<u:ListPresetsResponse xmlns:u=\"" + URN_RCS + "\">" +
                "<CurrentPresetNameList>FactoryDefaults</CurrentPresetNameList>" +
                "</u:ListPresetsResponse>");
    }

    private static final String SINK_PROTOCOLS =
            "http-get:*:video/mp4:*," +
                    "http-get:*:application/vnd.apple.mpegurl:*," +
                    "http-get:*:application/x-mpegurl:*," +
                    "http-get:*:video/mp2t:*," +
                    "http-get:*:video/x-flv:*," +
                    "http-get:*:video/x-matroska:*," +
                    "http-get:*:video/avi:*," +
                    "http-get:*:video/quicktime:*," +
                    "http-get:*:video/3gpp:*," +
                    "http-get:*:audio/mpeg:*," +
                    "http-get:*:audio/mp4:*," +
                    "http-get:*:audio/x-flac:*," +
                    "http-get:*:audio/x-wav:*," +
                    "http-get:*:image/jpeg:*," +
                    "http-get:*:image/png:*";

    public static String getProtocolInfo() {
        return envelope("<u:GetProtocolInfoResponse xmlns:u=\"" + URN_CM + "\">" +
                "<Source></Source>" +
                "<Sink>" + SINK_PROTOCOLS + "</Sink>" +
                "</u:GetProtocolInfoResponse>");
    }

    public static String getCurrentConnectionIDs() {
        return envelope("<u:GetCurrentConnectionIDsResponse xmlns:u=\"" + URN_CM + "\">" +
                "<ConnectionIDs>0</ConnectionIDs>" +
                "</u:GetCurrentConnectionIDsResponse>");
    }

    public static String getCurrentConnectionInfo() {
        return envelope("<u:GetCurrentConnectionInfoResponse xmlns:u=\"" + URN_CM + "\">" +
                "<RcsID>0</RcsID><AVTransportID>0</AVTransportID>" +
                "<ProtocolInfo>http-get:*:video/mp4:*</ProtocolInfo>" +
                "<PeerConnectionManager></PeerConnectionManager>" +
                "<PeerConnectionID>-1</PeerConnectionID>" +
                "<Direction>Input</Direction><Status>OK</Status>" +
                "</u:GetCurrentConnectionInfoResponse>");
    }

    // ═══════════════ 工具：时间与转义 ═══════════════

    /** "H:MM:SS(.fff)" → 毫秒；解析失败返回 -1。 */
    public static long parseHms(String text) {
        if (text == null) return -1;
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("^(\\d+):(\\d{1,2}):(\\d{1,2})(?:\\.(\\d+))?$")
                .matcher(text.trim());
        if (!m.matches()) return -1;
        long h = Long.parseLong(m.group(1));
        long min = Long.parseLong(m.group(2));
        long s = Long.parseLong(m.group(3));
        String frac = m.group(4);
        long ms = frac == null ? 0 : (long) (Double.parseDouble("0." + frac) * 1000);
        return h * 3600000L + min * 60000L + s * 1000L + ms;
    }

    /** 毫秒 → "H:MM:SS"。 */
    public static String renderHms(long ms) {
        long total = Math.max(0, ms) / 1000;
        return String.format(java.util.Locale.US, "%d:%02d:%02d",
                total / 3600, (total % 3600) / 60, total % 60);
    }

    public static String escape(String s) {
        if (s == null) return "";
        StringBuilder out = new StringBuilder(Math.max(16, s.length()));
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '&':
                    out.append("&amp;");
                    break;
                case '<':
                    out.append("&lt;");
                    break;
                case '>':
                    out.append("&gt;");
                    break;
                case '"':
                    out.append("&quot;");
                    break;
                case '\'':
                    out.append("&apos;");
                    break;
                default:
                    if (c < 0x20 && c != '\t' && c != '\n' && c != '\r') {
                        out.append(' ');
                    } else {
                        out.append(c);
                    }
            }
        }
        return out.toString();
    }
}
