package com.mewbox.tv.ui.detail

import com.mewbox.tv.api.tmdb.TmdbCache
import com.mewbox.tv.api.tmdb.TmdbClient
import com.mewbox.tv.api.tmdb.TmdbHttpException
import com.mewbox.tv.api.tmdb.TmdbRepository
import com.mewbox.tv.api.tmdb.bean.TmdbDetail
import com.mewbox.tv.api.tmdb.bean.TmdbEpisode
import com.mewbox.tv.api.tmdb.bean.TmdbMedia
import com.mewbox.tv.api.tmdb.bean.TmdbSeasonDetail
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import timber.log.Timber
import javax.inject.Inject

/**
 * 负责详情页 TMDB 影视元数据拉取、智能推荐匹配、弹窗多维搜索与手动修正持久化
 */
class DetailTmdbCoordinator @Inject constructor(
    private val tmdbClient: TmdbClient,
    private val tmdbCache: TmdbCache,
    private val tmdbRepository: TmdbRepository,
) {

    companion object {
        /** searchMulti 的预算：弹窗实测约 3s 返回，留足代理/弱网余量，避免静默超时 */
        private const val SEARCH_TIMEOUT_MS = 10_000L
    }

    /**
     * 异步两段式拉取 TMDB 海报、Logo、评分与演职员信息
     * @param onQuick 第一段：轻量搜索命中后立即回调海报与横版背景图
     * @param onLoaded 第二段：完整大 JSON 加载完成，回填评分、简介、Logo 与演职员
     */
    fun loadTmdbInfo(
        scope: CoroutineScope,
        vodName: String,
        onLoaded: (detail: TmdbDetail, imageBase: String, overrideSeason: Int?) -> Unit,
        onQuick: ((poster: String?, backdrop: String?) -> Unit)? = null,
    ): Job = scope.launch {
        try {
            Timber.i("TMDB 自动匹配启动: $vodName")
            val config = tmdbRepository.getTmdbConfig()
            Timber.i("TMDB 配置读取完成: enable=${config.enable}")
            if (!config.enable || config.apiKey.isBlank()) {
                Timber.d("TMDB 未启用或未配置 Key，跳过: $vodName")
                return@launch
            }

            val cleaned = TmdbClient.cleanTitle(vodName)
            if (cleaned.isBlank()) {
                Timber.d("TMDB 片名清洗后为空，跳过: $vodName")
                return@launch
            }

            val cachedMatch = tmdbCache.getMatchByTitle(cleaned)
            if (cachedMatch != null) {
                val cached = cachedMatch.detail
                val overrideSeason = cachedMatch.overrideSeason
                Timber.i("TMDB 缓存命中: $cleaned, overrideSeason=$overrideSeason")
                onLoaded(cached, config.imageBase, overrideSeason)
                // 兼容旧版磁盘手动修正缓存：若缺少 seasons 元数据，后台静默补拉一次以支持分集匹配
                if (cached.mediaType == "tv" && cached.seasons.isEmpty() && cached.id > 0) {
                    val fresh = tmdbClient.fetchDetail("tv", cached.id).getOrNull()
                    if (fresh != null && fresh.id > 0 && fresh.seasons.isNotEmpty()) {
                        if (tmdbCache.hasManualOverride(cleaned)) {
                            tmdbCache.putManualOverride(cleaned, fresh, overrideSeason)
                        } else {
                            tmdbCache.putDetailByTitle(cleaned, fresh)
                            tmdbCache.putDetail(fresh.mediaType, fresh.id, fresh)
                        }
                        onLoaded(fresh, config.imageBase, overrideSeason)
                    }
                }
                return@launch
            }

            if (tmdbCache.isNegative(cleaned)) {
                Timber.d("TMDB 负缓存命中，跳过搜索: $cleaned")
                return@launch
            }
            Timber.i("TMDB 开始 searchMulti: $cleaned")

            // 第一段：带超时的 searchMulti。超时属于「本次没拿到结果」而非「TMDB 无收录」，
            // 必须与外部取消区分开：超时要留日志、且绝不写负缓存，下次进详情页还能重试。
            val searchResult = runCatching {
                withTimeout(SEARCH_TIMEOUT_MS) { tmdbClient.searchMulti(cleaned) }
            }.getOrElse { e ->
                when (e) {
                    is TimeoutCancellationException -> {
                        Timber.w("TMDB searchMulti 超时(${SEARCH_TIMEOUT_MS}ms): $cleaned（不打负缓存，下次进入可重试）")
                        return@launch
                    }
                    is CancellationException -> throw e
                    else -> {
                        Timber.w(e, "TMDB searchMulti 失败: $cleaned")
                        return@launch
                    }
                }
            }

            val searchRes = searchResult.getOrNull()
            if (searchRes == null) {
                // 网络或 HTTP 错误，绝不打负缓存
                Timber.w("TMDB searchMulti 返回错误: $cleaned")
                return@launch
            }

            // 严格匹配优先；未命中不代表无收录 —— 译名差异（站源译名 vs TMDB 中文名）会让它返回 null，
            // 此时改用候选列表兜底，只有接口明确「零候选」才写负缓存。
            var best = TmdbClient.pickBestMatch(cleaned, searchRes)
            var isFallback = false
            if (best == null) {
                val candidates = searchRes.results.filter { it.mediaType != "person" }
                if (candidates.isEmpty()) {
                    Timber.i("TMDB 接口返回零候选，写入负缓存: $cleaned")
                    tmdbCache.markNegative(cleaned)
                    return@launch
                }
                best = TmdbClient.pickFallbackMatch(cleaned, searchRes)
                if (best == null) {
                    Timber.i("TMDB 候选均不可用，保留站源海报: $cleaned")
                    return@launch
                }
                isFallback = true
            }
            val chosen = best ?: return@launch
            if (isFallback) {
                Timber.i("TMDB 严格匹配未命中，采用兜底候选: $cleaned -> ${chosen.displayTitle} (id=${chosen.id}, ${chosen.mediaType})")
            }

            // 第一段出图：backdrop 与 poster 尺寸与后续保持统一（w1280 / w780）
            onQuick?.invoke(
                TmdbClient.imageUrl(config.imageBase, chosen.posterPath, "w780").ifEmpty { null },
                TmdbClient.imageUrl(config.imageBase, chosen.backdropPath, "w1280").ifEmpty { null },
            )

            // 第二段：后台补齐评分、演职员、多图等元数据
            val detail = tmdbClient.fetchDetail(chosen.mediaType, chosen.id).getOrNull()
            if (detail != null) {
                tmdbCache.putDetailByTitle(cleaned, detail)
                tmdbCache.putDetail(chosen.mediaType, chosen.id, detail)
                onLoaded(detail, config.imageBase, null)
            } else {
                Timber.w("TMDB fetchDetail 失败: ${chosen.mediaType}/${chosen.id} ($cleaned)")
            }
        } catch (e: CancellationException) {
            Timber.i("TMDB 协程被取消: $vodName")
            throw e
        } catch (e: Exception) {
            Timber.w(e, "获取 TMDB 增强信息失败: $vodName")
        } finally {
            Timber.i("TMDB 协程结束: $vodName")
        }
    }

    /**
     * 并发拉取指定季的分集详情（优先读取内存缓存，未命中季并发请求并回填缓存）。
     */
    fun loadSeasonEpisodes(
        scope: CoroutineScope,
        tmdbDetail: TmdbDetail,
        seasonNumbers: List<Int>,
        onLoaded: (Map<Int, List<TmdbEpisode>>) -> Unit,
    ): Job = scope.launch {
        if (tmdbDetail.mediaType != "tv" || tmdbDetail.id <= 0 || seasonNumbers.isEmpty()) {
            return@launch
        }
        try {
            val config = tmdbRepository.getTmdbConfig()
            if (!config.enable || config.apiKey.isBlank()) {
                return@launch
            }

            val merged = linkedMapOf<Int, List<TmdbEpisode>>()
            val missing = mutableListOf<Int>()
            for (season in seasonNumbers.distinct()) {
                val cached = tmdbCache.getSeason(tmdbDetail.id, season)
                if (cached != null) {
                    merged[season] = cached.episodes
                } else {
                    missing.add(season)
                }
            }

            if (missing.isNotEmpty()) {
                val fetched = coroutineScope {
                    missing.map { season ->
                        async {
                            val result = runCatching {
                                withTimeout(SEARCH_TIMEOUT_MS) {
                                    tmdbClient.fetchSeason(tmdbDetail.id, season)
                                }
                            }.getOrElse { e ->
                                when (e) {
                                    is TimeoutCancellationException -> {
                                        Timber.w("TMDB fetchSeason 超时(${SEARCH_TIMEOUT_MS}ms): tvId=${tmdbDetail.id}, season=$season")
                                        Result.failure(e)
                                    }
                                    is CancellationException -> throw e
                                    else -> {
                                        Timber.w(e, "TMDB fetchSeason 异常: tvId=${tmdbDetail.id}, season=$season")
                                        Result.failure(e)
                                    }
                                }
                            }
                            season to result
                        }
                    }.awaitAll()
                }
                for ((season, result) in fetched) {
                    val detail = result.getOrNull()
                    if (detail != null) {
                        tmdbCache.putSeason(tmdbDetail.id, season, detail)
                        merged[season] = detail.episodes
                    } else {
                        val err = result.exceptionOrNull()
                        if (err is TmdbHttpException && err.statusCode == 404) {
                            // 404 代表 TMDB 明确不存在该季，写入空缓存避免重复无效请求
                            val emptySeason = TmdbSeasonDetail(seasonNumber = season, episodes = emptyList())
                            tmdbCache.putSeason(tmdbDetail.id, season, emptySeason)
                            merged[season] = emptyList()
                        } else if (err != null && err !is TimeoutCancellationException) {
                            Timber.w("TMDB fetchSeason 失败: tvId=${tmdbDetail.id}, season=$season, msg=${err.message}")
                        }
                    }
                }
            }

            if (merged.isNotEmpty()) {
                onLoaded(merged)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(e, "加载 TMDB 分集元数据失败: tvId=${tmdbDetail.id}")
        }
    }

    /**
     * 打开 TMDB 修正匹配弹窗并初始化状态
     */
    fun openTmdbMatchDialog(
        scope: CoroutineScope,
        vodName: String,
        currentDisplayTitle: String?,
        onReady: (initialKeyword: String, isConfigured: Boolean, imageBase: String) -> Unit,
        onAutoSearch: (keyword: String) -> Unit,
    ) {
        val initialKeyword = currentDisplayTitle?.takeIf { it.isNotBlank() }
            ?: TmdbClient.cleanTitle(vodName).ifBlank { vodName }

        scope.launch {
            val config = tmdbRepository.getTmdbConfig()
            val isConfigured = config.enable && config.apiKey.isNotBlank()
            onReady(initialKeyword, isConfigured, config.imageBase)
            if (isConfigured && initialKeyword.isNotBlank()) {
                onAutoSearch(initialKeyword)
            }
        }
    }

    /**
     * 执行 TMDB 搜索（支持片名关键字与纯数字 TMDB ID 搜索）
     */
    fun searchTmdb(
        scope: CoroutineScope,
        query: String,
        onStart: (keyword: String) -> Unit,
        onSuccess: (results: List<TmdbMedia>, error: String?) -> Unit,
        onError: (errorMsg: String, isNotConfigured: Boolean) -> Unit,
    ) {
        val trimmed = query.trim()
        if (trimmed.isBlank()) {
            onError("请输入片名或 TMDB ID", false)
            return
        }

        scope.launch {
            val config = tmdbRepository.getTmdbConfig()
            if (!config.enable || config.apiKey.isBlank()) {
                onError("TMDB 未开启或未配置 API Key，请在设置中配置", true)
                return@launch
            }

            onStart(trimmed)

            try {
                val results = mutableListOf<TmdbMedia>()
                val numericId = trimmed.toIntOrNull()
                if (numericId != null && numericId > 0) {
                    val movieRes = tmdbClient.fetchDetail("movie", numericId).getOrNull()
                    if (movieRes != null && movieRes.id > 0) {
                        results.add(
                            TmdbMedia(
                                id = movieRes.id,
                                rawMediaType = "movie",
                                title = movieRes.title,
                                originalTitle = movieRes.originalTitle,
                                overview = movieRes.overview,
                                posterPath = movieRes.posterPath,
                                backdropPath = movieRes.backdropPath,
                                releaseDate = movieRes.releaseDate,
                                voteAverage = movieRes.voteAverage,
                                voteCount = movieRes.voteCount,
                            )
                        )
                    }
                    val tvRes = tmdbClient.fetchDetail("tv", numericId).getOrNull()
                    if (tvRes != null && tvRes.id > 0) {
                        results.add(
                            TmdbMedia(
                                id = tvRes.id,
                                rawMediaType = "tv",
                                name = tvRes.name,
                                originalName = tvRes.originalName,
                                overview = tvRes.overview,
                                posterPath = tvRes.posterPath,
                                backdropPath = tvRes.backdropPath,
                                firstAirDate = tvRes.firstAirDate,
                                voteAverage = tvRes.voteAverage,
                                voteCount = tvRes.voteCount,
                            )
                        )
                    }
                }

                val searchRes = tmdbClient.searchMulti(trimmed).getOrNull()
                if (searchRes != null) {
                    for (item in searchRes.results) {
                        if (item.mediaType == "person") continue
                        if (results.none { it.id == item.id && it.mediaType == item.mediaType }) {
                            results.add(item)
                        }
                    }
                }

                val errorMsg = if (results.isEmpty()) "未搜索到匹配的影片，请尝试修改关键词" else null
                onSuccess(results, errorMsg)
            } catch (e: Exception) {
                Timber.w(e, "搜索 TMDB 失败: $trimmed")
                onError("搜索失败: ${e.message ?: "网络异常"}", false)
            }
        }
    }

    /**
     * 拉取候选条目的完整 TMDB 详情，供单季直接绑定或多季进入选季步骤。
     */
    fun fetchMatchDetail(
        scope: CoroutineScope,
        media: TmdbMedia,
        onStart: () -> Unit,
        onSuccess: (detail: TmdbDetail, imageBase: String) -> Unit,
        onError: (errorMsg: String) -> Unit,
    ): Job = scope.launch {
        onStart()
        try {
            val config = tmdbRepository.getTmdbConfig()
            val detail = tmdbClient.fetchDetail(media.mediaType, media.id).getOrNull()
            if (detail == null) {
                onError("获取影视详情失败，请重试")
                return@launch
            }
            tmdbCache.putDetail(detail.mediaType, detail.id, detail)
            onSuccess(detail, config.imageBase)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.e(e, "拉取 TMDB 候选详情失败: mediaId=${media.id}")
            onError("获取影视详情失败: ${e.message}")
        }
    }

    /**
     * 保存手动修正匹配条目及可选季覆盖到本地缓存。
     */
    fun saveManualTmdbMatch(
        scope: CoroutineScope,
        detail: TmdbDetail,
        overrideSeason: Int?,
        vodName: String,
        onSuccess: (detail: TmdbDetail, imageBase: String, overrideSeason: Int?) -> Unit,
        onError: (errorMsg: String) -> Unit,
    ): Job = scope.launch {
        try {
            val config = tmdbRepository.getTmdbConfig()
            val rawName = vodName.ifBlank { detail.displayTitle }
            val cleaned = TmdbClient.cleanTitle(rawName).ifBlank { rawName.trim() }
            if (cleaned.isNotBlank()) {
                tmdbCache.putManualOverride(cleaned, detail, overrideSeason)
            }
            tmdbCache.putDetail(detail.mediaType, detail.id, detail)
            onSuccess(detail, config.imageBase, overrideSeason)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.e(e, "保存手动 TMDB 匹配失败: mediaId=${detail.id}, overrideSeason=$overrideSeason")
            onError("修正匹配失败: ${e.message}")
        }
    }
}

