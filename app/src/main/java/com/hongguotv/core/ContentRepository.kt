// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.core

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import org.json.JSONObject
import org.json.JSONArray
import java.io.IOException
import java.util.concurrent.TimeUnit

internal fun JSONArray.objects() = (0 until length()).mapNotNull { optJSONObject(it) }
internal fun JSONObject.str(key: String) = if (isNull(key)) "" else optString(key, "").trim()
internal fun cleanUrl(s: String) = s.replace("\\/","/").replace("\\u002F","/",ignoreCase=true).replace("\\u0026","&").replace("&amp;","&")
data class Series(val id: String, val title: String, val cover: String = "", val description: String = "", val badge: String = "", val tags: String = "") {
    fun toJson() = JSONObject().put("id",id).put("title",title).put("cover",cover).put("description",description).put("badge",badge).put("tags",tags)
    companion object { fun fromJson(o: JSONObject) = Series(o.str("id"),o.str("title"),o.str("cover"),o.str("description"),o.str("badge"),o.str("tags")) }
}
data class Detail(val series: Series, val episodes: List<String>)
data class RankPosition(val rank: Int?, val heat: String)
data class ComicRanking(val positions: Map<String,RankPosition>, val totalPages: Int, val updatedText: String)
data class CatalogPage(val items: List<Series>, val hasMore: Boolean, val ranking: ComicRanking? = null)
data class StreamInfo(val url: String, val key: ByteArray?, val quality: String)
class SearchSessionExpiredException: IOException("搜索结果已过期，请从第 1 页重新搜索")

class ContentRepository(val http: OkHttpClient = OkHttpClient.Builder().connectTimeout(15,TimeUnit.SECONDS).readTimeout(30,TimeUnit.SECONDS).callTimeout(45,TimeUnit.SECONDS).build(), private val clock: () -> Long = System::currentTimeMillis) {
    private val signer = Signer()
    private val site = "https://hongguoduanju.com"
    private data class SearchCursor(val searchId: String, val passback: String, val offset: Int?, val updatedAt: Long)
    private val searchCursors=linkedMapOf<Triple<ContentType,String,Int>,SearchCursor>()
    private fun text(url: String, signed: Signer.Request? = null, acceptJson: Boolean = false): String {
        val result=fetchOnce(url,signed,acceptJson)
        // 非凡TV适配：旧版真机实测兑底——字节边缘节点偶发空回包，空响应重发一次再放弃
        if(result.isBlank()) { runCatching { Thread.sleep(300) }; return fetchOnce(url,signed,acceptJson) }
        return result
    }
    private fun fetchOnce(url: String, signed: Signer.Request?, acceptJson: Boolean): String {
        val request = Request.Builder().url(url).header("User-Agent",VendorConstants.VIDEO_UA).header("Accept-Language","zh-CN,zh;q=0.9")
        if(acceptJson) request.header("Accept","application/json")   // 非凡TV适配：旧版 fallback 拉取带此头
        signed?.headers?.forEach { (k,v) -> request.header(k,v) }
        // 非凡TV适配：okhttp4 扩展 toRequestBody/toMediaType → okhttp3 3.12 静态方法
        signed?.body?.let { request.post(RequestBody.create(okhttp3.MediaType.parse("application/json; charset=utf-8"), it)) }
        return RequestScope.execute(http.newCall(request.build())) { response ->
            if (!response.isSuccessful) throw IOException("内容请求失败（HTTP ${response.code()}）")   // 非凡TV适配：okhttp3 方法调用
            val body = response.body() ?: throw IOException("内容响应为空")
            if (body.contentLength() > 16*1024*1024) throw IOException("内容响应过大")
            val input=body.byteStream(); val out=java.io.ByteArrayOutputStream(); val buffer=ByteArray(8192)
            while(out.size()<=16*1024*1024) { val n=input.read(buffer); if(n<0) break; out.write(buffer,0,n) }; val bytes=out.toByteArray()
            if(bytes.size > 16*1024*1024) throw IOException("内容响应过大")
            String(bytes,Charsets.UTF_8)
        }
    }
    private fun router(url: String) = extractRouter(text(url)).getJSONObject("loaderData")
    private fun card(item: JSONObject): Series {
        val o=item.optJSONObject("video_data") ?: item
        val count=o.optInt("episode_cnt",o.optJSONObject("series_episode_info")?.optInt("episode_cnt",0) ?: 0)
        val tags=o.optJSONArray("tags") ?: o.optJSONArray("category_list") ?: JSONArray()
        return Series(o.str("series_id"),o.str("series_name").ifEmpty { o.str("series_title").ifEmpty { item.str("name") } },cleanUrl(o.str("series_cover")),o.str("series_intro"),o.str("episode_right_text").ifEmpty { if(count>0) "全 ${count} 集" else "" },(0 until minOf(tags.length(),5)).joinToString(" · ") { tags.optJSONObject(it)?.str("name") ?: tags.optString(it) })
    }
    private fun valid(rows: List<Series>) = rows.filter { it.id.matches(Regex("[0-9]{1,30}")) && it.title.isNotBlank() }.distinctBy { it.id }
    fun comicRanking(page: Int = 1): CatalogPage {
        require(page in 1..100)
        return ComicRank.parse(text("$site/rank/hot-comic-drama?page=$page"),page)
    }
    fun home(page: Int = 1, type: ContentType = ContentType.SHORT): CatalogPage {
        require(page in 1..100)
        if(type==ContentType.COMIC) return comicRanking(page)
        val data=router("$site/category?tab=1&sort_type=1"+if(page>1) "&page=$page" else "")
        val section=data.optJSONObject("category_page") ?: data.optJSONObject("category_$") ?: throw IOException("首页数据结构已变化")
        val rows=section.optJSONArray("recommendList") ?: section.optJSONObject("categoryData")?.optJSONArray("recommendList") ?: throw IOException("首页数据暂不可用")
        val items=valid(rows.objects().map(::card))
        val lastPage=section.optJSONObject("pagination")?.optInt("totalPages",100) ?: 100
        return CatalogPage(items,items.isNotEmpty() && page<minOf(lastPage,100))
    }
    fun search(keyword: String, page: Int = 1, type: ContentType = ContentType.SHORT): CatalogPage {
        require(keyword.isNotBlank() && keyword.length<=80 && page in 1..100)
        // The website search does not constrain content type. Never use it for comics.
        if(type==ContentType.COMIC) return appSearch(keyword,page,type)
        try { val result=appSearch(keyword,page,type); if(result.items.isNotEmpty() || !result.hasMore) return result } catch (e: Throwable) { if(e is SearchSessionExpiredException) throw e; /* Website fallback for short dramas only. */ }
        val data=router("$site/search/${Signer.encode(keyword)}?page=$page")
        val section=data.optJSONObject("search_(keyword)/page") ?: data.optJSONObject("search_page") ?: throw IOException("搜索数据暂不可用")
        val rows=section.optJSONArray("searchList") ?: throw IOException("搜索数据结构已变化")
        val items=valid(rows.objects().map(::card))
        return CatalogPage(items,items.isNotEmpty() && page<100)
    }
    private fun appSearch(keyword: String, page: Int, type: ContentType): CatalogPage {
        val values=VendorConstants.device.toMutableMap()
        for(k in listOf("version_code","manifest_version_code","update_version_code","pv_player")) values[k]="72232"
        values["version_name"]="7.2.2.32"
        values.putAll(linkedMapOf("query" to keyword,"count" to "20","offset" to ((page-1)*20).toString(),"tab_type" to type.searchTab.toString(),"bookshelf_search_plan" to "4","use_correct" to "true","user_is_login" to "0"))
        val cursor=synchronized(searchCursors) {
            val now=clock()
            searchCursors.entries.removeAll { now-it.value.updatedAt>300000 || (page==1 && it.key.first==type && it.key.second==keyword) }
            searchCursors[Triple(type,keyword,page-1)]
        }
        if(type==ContentType.COMIC && page>1 && cursor==null) throw SearchSessionExpiredException()
        cursor?.let {
            if(it.searchId.isNotBlank()) values["search_id"]=it.searchId
            if(it.passback.isNotBlank()) values["passback"]=it.passback
            it.offset?.takeIf { offset -> offset>=0 }?.let { offset -> values["offset"]=offset.toString() }
        }
        val signed=signer.sign("https://api5-normal-sinfonlinea.fqnovel.com/reading/bookapi/search/tab/v",values)
        val data=JSONObject(text(signed.url,signed))
        if(data.optInt("code",-1)!=0) throw IOException("搜索接口暂不可用")
        val tabs=data.optJSONArray("search_tabs") ?: data.optJSONObject("data")?.optJSONArray("search_tabs") ?: throw IOException("搜索格式异常")
        val tab=tabs.objects().firstOrNull { it.optInt("tab_type")==type.searchTab } ?: throw IOException("${type.label}搜索暂不可用")
        val list=mutableListOf<Series>()
        for(cell in (tab.optJSONArray("data") ?: JSONArray()).objects()) {
            val cells=mutableListOf(cell)
            runCatching { JSONObject(cell.str("lynx_data")).optJSONArray("cell_data")?.objects() }.getOrNull()?.let { cells.addAll(it) }
            for(row in cells) {
                val video=row.optJSONArray("video_data")?.objects()?.firstOrNull() ?: continue
                val id=video.str("series_id").ifEmpty { row.str("book_id").ifEmpty { row.str("search_result_id") } }
                val title=row.optJSONObject("search_high_light")?.optJSONObject("title")?.str("text").orEmpty().ifEmpty { video.str("title").ifEmpty { row.str("cell_name") } }
                val count=video.optInt("episode_cnt")
                list+=Series(id,title,cleanUrl(video.str("cover").ifEmpty { video.str("cover_url") }),video.str("video_desc"),if(count>0) "全 $count 集" else video.str("rec_text"),video.str("sub_title"))
            }
        }
        synchronized(searchCursors) {
            searchCursors[Triple(type,keyword,page)]=SearchCursor(tab.str("search_id"),tab.str("passback"),tab.str("next_offset").toIntOrNull(),clock())
            while(searchCursors.size>100) searchCursors.remove(searchCursors.keys.first())
        }
        return CatalogPage(valid(list),tab.optBoolean("has_more",false) && page<100)
    }
    fun detail(id: String): Detail {
        require(id.matches(Regex("[0-9]{1,30}")))
        val o=router("$site/detail?series_id=$id").optJSONObject("detail_page")?.optJSONObject("seriesDetail") ?: throw IOException("剧集详情暂不可用")
        val raw=o.optJSONArray("vid_list") ?: throw IOException("分集暂不可用")
        val episodes=(0 until raw.length()).map { raw.getString(it) }
        if(episodes.isEmpty() || episodes.any { !it.matches(Regex("[0-9]{1,30}")) } || episodes.distinct().size!=episodes.size) throw IOException("分集数据异常")
        return Detail(card(o).copy(id=id),episodes)
    }
    fun stream(id: String, maxQuality: Int = 1080): StreamInfo {
        require(id.matches(Regex("[0-9]{1,30}")))
        // v2.1.75 主通道：老版单集接口 video_model/v1（2026-10-13 风控后唯一存活，
        // 非凡短剧手机+PC 双实测全集可播，含超出网页免费额度的集数）
        try { return streamViaVideoModel(id, maxQuality) }
        catch (e: Throwable) {
            // v2.1.76：失败原因写外部日志（文件管理器可见），不再静默
            try { com.github.tvbox.osc.base.App.trace("HG stream video_model 失败: ${e.javaClass.simpleName}: ${e.message?.take(160)}") } catch (_: Throwable) {}
            // 新通道失败（接口被封/个别剧无流）→ 落老通道 multi_video_model
            // （当前被风控会抛错），再由上层落 WebView 网页兜底，链路完整
        }
        val payload="""{"biz_param":{"detail_page_version":0,"device_level":3,"disable_digg_stat":false,"need_all_video_definition":true,"need_mp4_align":false,"use_os_player":false,"use_server_dns":false,"video_platform":1024},"mixed_video_id_map":{"1004":["$id"]}}""".toByteArray()
        val signed=signer.sign("https://api5-normal-sinfonlineb.fqnovel.com/novel/player/multi_video_model/v1/",VendorConstants.device,payload)
        val data=JSONObject(text(signed.url,signed))
        if(data.optInt("Code",data.optInt("code",0))!=0) throw IOException("播放接口暂不可用")
        val map=data.optJSONObject("data") ?: throw IOException("播放信息为空")
        val entry=map.optJSONObject(id) ?: map.keys().asSequence().mapNotNull { map.optJSONObject(it) }.firstOrNull() ?: throw IOException("播放信息为空")
        val model=entry.optJSONObject("video_model") ?: JSONObject(entry.str("video_model"))
        val raw=model.opt("fallback_api")
        val fallback=when(raw) { is JSONObject -> raw.str("fallback_api"); is JSONArray -> raw.optString(0); else -> runCatching { JSONObject(raw.toString()).str("fallback_api") }.getOrDefault(raw.toString()) }
        if(!fallback.startsWith("https://") && !fallback.startsWith("http://")) throw IOException("播放地址格式异常")
        val info=JSONObject(text(fallback,acceptJson=true)).optJSONObject("video_info")?.optJSONObject("data") ?: throw IOException("没有播放资源")
        val videoList=info.optJSONObject("video_list") ?: throw IOException("没有可用清晰度")
        // ByteVC2 resources can expose playable audio but no video track in Android's MP4 extractor.
        // Keep missing legacy codec labels usable, but never select a known incompatible variant.
        // 非凡TV适配：恢复旧版 HongguoStreamResolver 选流策略——非加密流（spade_a 空）优先于清晰度，
        // 直接以明文直链播放，避开严格解密链；仅当没有满足清晰度上限的非加密流时才退回加密流。
        val rows=videoList.keys().asSequence().mapNotNull { k -> videoList.optJSONObject(k)?.let { k to it } }.filter {
            it.second.str("main_url").isNotEmpty() && it.second.str("codec_type").lowercase() !in setOf("bytevc2","bvc2")
        }.map { (k,o) -> Triple(qualityNumber(o.str("quality_desc").ifEmpty { o.str("height").ifEmpty { o.str("vheight").ifEmpty { o.str("quality").ifEmpty { k } } } }),o.str("spade_a").isNotEmpty(),o) }.toList()
        if(rows.isEmpty()) throw IOException("没有电视可播放的清晰度，请稍后再试或选择其他剧集")
        // 排序与旧版一致：非加密优先，其次清晰度降序；先选 ≤maxQuality 非加密，再退回 ≤maxQuality 任意，兼容取首位
        val sorted=rows.sortedWith(compareBy<Triple<Int,Boolean,JSONObject>> { it.second }.thenByDescending { it.first })
        var selected=sorted.first()
        sorted.firstOrNull { !it.second && it.first<=maxQuality }?.let { selected=it }
        if(selected.second) sorted.firstOrNull { it.first<=maxQuality }?.let { selected=it }
        val item=selected.third; var url=cleanUrl(item.str("main_url")); val seed=info.str("key_seed")
        if(seed.isNotEmpty()) url=MediaCrypto.decryptUrl(url,decode64(seed))
        if(!url.startsWith("https://") && !url.startsWith("http://")) throw IOException("播放地址无效")
        val key=item.str("spade_a").takeIf { it.isNotEmpty() }?.let(MediaCrypto::deriveKey)
        val quality=if(selected.first>0) "${selected.first}P"+(if(selected.first>maxQuality) "（兼容资源）" else "") else "自动"
        return StreamInfo(url,key,quality)
    }
    /**
     * v2.1.75 主通道：老版单集接口 video_model/v1（短剧之家TV v2.0.5 同款，
     * 2026-10-13 风控后唯一存活路径，全集有效含免费额度外集数）。
     * 与 Java 侧 HongguoStreamResolver.resolveViaVideoModel 完全同构：
     *  - 请求体 {"video_id":vid,"biz_param":{need_all_video_definition,device_level,use_os_player}}
     *  - 响应 data.video_model 是 JSON 字符串（解开再取 video_list 数组）
     *  - main_url 为明文直链（无 key_seed URL 解密步骤）
     *  - 流内容全部 CENC-AES-CTR 加密，密钥在 encrypt_info.spade_a（老结构顶层 spade_a）
     *  - gear_des_key "0:MP4|1:encrypt|2:codec|4:分辨率"：360~720p 档是 bytevc2(VVC)
     *    Android MP4 抽取器解不了，1080p 档 hvc1(HEVC) 电视盒子普遍可硬解 → 沿用排除+选流策略
     */
    private fun streamViaVideoModel(id: String, maxQuality: Int): StreamInfo {
        // 1. 请求体（biz_param 带上才能拿全部清晰度档，实测5流含1080p）
        val payload="""{"video_id":"$id","biz_param":{"need_all_video_definition":true,"device_level":3,"use_os_player":false}}""".toByteArray()
        // 2. 签名 + 调接口
        val signed=signer.sign("https://api5-normal-sinfonlineb.fqnovel.com/novel/player/video_model/v1/",VendorConstants.device,payload)
        val data=JSONObject(text(signed.url,signed))
        val code=data.optInt("Code",data.optInt("code",0))
        if(code!=0) throw IOException("video_model接口暂不可用 code=$code")
        // 3. data.video_model 是 JSON 字符串，解开取 video_list
        val dataObj=data.optJSONObject("data") ?: throw IOException("播放信息为空")
        val model=dataObj.optJSONObject("video_model") ?: JSONObject(dataObj.str("video_model"))
        val list=model.optJSONArray("video_list") ?: throw IOException("没有可用清晰度")
        if(list.length()==0) throw IOException("没有可用清晰度")
        // 4. 收集可用流（排除 bytevc2/bvc2——Android MP4 抽取器不兼容）
        data class Cand(val o: JSONObject, val q: Int, val encrypted: Boolean, val spadeA: String)
        val cands=mutableListOf<Cand>()
        for(i in 0 until list.length()) {
            val o=list.optJSONObject(i) ?: continue
            if(o.str("main_url").isEmpty()) continue
            // 编码/分辨率从 gear_des_key 取（老字段 codec_type 兜底）
            var codec=o.str("codec_type").lowercase()
            var resTag=""
            for(seg in o.str("gear_des_key").split("|")) {
                if(seg.startsWith("2:") && codec.isEmpty()) codec=seg.substring(2).lowercase()
                else if(seg.startsWith("4:")) resTag=seg.substring(2)
            }
            if(codec.contains("bytevc2") || codec.contains("bvc2")) continue
            // 流密钥：新结构 encrypt_info.spade_a（老结构顶层 spade_a 兼容）
            var spadeA=""
            o.optJSONObject("encrypt_info")?.let { spadeA=it.str("spade_a") }
            if(spadeA.isEmpty()) spadeA=o.str("spade_a")
            var q=qualityNumber(resTag)
            if(q==0) q=qualityNumber(o.str("quality_desc"))
            cands+=Cand(o,q,spadeA.isNotEmpty(),spadeA)
        }
        if(cands.isEmpty()) throw IOException("没有电视可播放的清晰度")
        // 5. 选流：非加密优先，其次清晰度降序（与老通道同策略）
        val sorted=cands.sortedWith(compareBy<Cand> { it.encrypted }.thenByDescending { it.q })
        var selected=sorted.first()
        sorted.firstOrNull { !it.encrypted && it.q<=maxQuality }?.let { selected=it }
        if(selected.encrypted) sorted.firstOrNull { it.q<=maxQuality }?.let { selected=it }
        // 6. main_url 此接口为明文直链（无需 key_seed URL 解密）
        val url=cleanUrl(selected.o.str("main_url"))
        if(!url.startsWith("https://") && !url.startsWith("http://")) throw IOException("播放地址格式异常")
        val key=selected.spadeA.takeIf { it.isNotEmpty() }?.let(MediaCrypto::deriveKey)
        val quality=if(selected.q>0) "${selected.q}P"+(if(selected.q>maxQuality) "（兼容资源）" else "") else "自动"
        return StreamInfo(url,key,quality)
    }
    companion object {
        fun extractRouter(html: String): JSONObject {
            val marker=html.indexOf("_ROUTER_DATA"); if(marker<0) throw IOException("页面没有内容数据")
            val first=html.indexOf('{',marker); if(first<0) throw IOException("页面数据格式错误")
            var depth=0; var quoted=false; var escaped=false
            for(i in first until html.length) {
                val ch=html[i]
                if(quoted) { if(escaped) escaped=false else if(ch=='\\') escaped=true else if(ch=='"') quoted=false; continue }
                when(ch) { '"' -> quoted=true; '{','[' -> depth++; '}',']' -> { depth--; if(depth==0) return JSONObject(html.substring(first,i+1)) } }
            }
            throw IOException("页面数据不完整")
        }
        fun qualityNumber(value: String): Int = Regex("2160|1440|1080|720|576|540|480|360").find(value)?.value?.toInt() ?: mapOf("1920" to 1080,"1280" to 720,"1024" to 576,"854" to 480,"640" to 360)[value] ?: value.toIntOrNull() ?: 0
    }
}
