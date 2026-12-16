package cn.ridge.mtb

// No server-provided host overrides or redirects for authenticated APIs.
internal val serviceOrigin = BuildConfig.API_ORIGIN
internal val serviceRegion = when (BuildConfig.DISTRIBUTION) {
    "china" -> "中国大陆"
    "play" -> "新加坡"
    else -> "隔离测试环境（仅限模拟数据）"
}
internal val serviceConfigured get() = !serviceOrigin.endsWith(".invalid")
