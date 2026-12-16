package cn.ridge.mtb

// No server-provided host overrides or redirects for authenticated APIs.
internal val serviceOrigin = BuildConfig.API_ORIGIN
internal val serviceRegion = if (BuildConfig.DEVICE_LAB) "新加坡隔离内测环境（仅限模拟数据）" else when (BuildConfig.DISTRIBUTION) {
    "china" -> "中国大陆"
    "play" -> "新加坡"
    else -> "隔离测试环境（仅限模拟数据）"
}
internal val serviceConfigured get() = !serviceOrigin.endsWith(".invalid")
