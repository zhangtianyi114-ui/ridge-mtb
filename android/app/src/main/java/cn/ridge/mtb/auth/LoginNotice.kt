package cn.ridge.mtb

import android.content.Context
import android.content.Intent
import android.net.Uri

internal const val FUSION_NOTICE =
    "https://terms.aliyun.com/legal-agreement/terms/suit_bu1_ali_cloud/suit_bu1_ali_cloud202112211045_86198.html"

internal fun Context.openLoginNotice(url: String) {
    val uri = Uri.parse(url)
    if (uri.scheme != "https" || uri.host.isNullOrBlank() || uri.userInfo != null) {
        hint("暂时无法打开这份协议，请稍后再试")
        return
    }
    runCatching { startActivity(Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE)) }
        .onFailure { hint("未找到可用浏览器") }
}
