package cn.ridge.mtb

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Process
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import com.alicom.fusion.auth.AlicomFusionAuthCallBack
import com.alicom.fusion.auth.AlicomFusionBusiness
import com.alicom.fusion.auth.AlicomFusionLog
import com.alicom.fusion.auth.HalfWayVerifyResult
import com.alicom.fusion.auth.error.AlicomFusionEvent
import com.alicom.fusion.auth.token.AlicomFusionAuthToken
import com.mobile.auth.gatewayauth.Constant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.IOException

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

// Only callable by this application. Open the carrier's terms in the browser
// without granting a WebView access to local files or JavaScript bridges.
class FusionPolicyActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        intent.getStringExtra(Constant.PROTOCOL_WEB_VIEW_URL)?.let(::openLoginNotice)
        finish()
    }
}

internal fun supportsFusion(): Boolean {
    // The vendor ships arm64, armv7 and x86, but no x86_64 native libraries.
    val arch = if (Process.is64Bit()) Build.SUPPORTED_64_BIT_ABIS else Build.SUPPORTED_32_BIT_ABIS
    return arch.firstOrNull() in setOf("arm64-v8a", "armeabi-v7a", "x86")
}

private const val SCENE = "100001"
private class Callbacks(private val sdk: AlicomFusionBusiness) : AlicomFusionAuthCallBack {
    val ready = CompletableDeferred<Unit>()
    val verified = CompletableDeferred<String>()
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private fun fail(reason: LoginIssue.Reason) {
        ready.completeExceptionally(LoginIssue(reason))
        verified.completeExceptionally(LoginIssue(reason))
    }

    override fun onSDKTokenAuthSuccess() { ready.complete(Unit) }
    override fun onSDKTokenAuthFailure(token: AlicomFusionAuthToken?, event: AlicomFusionEvent?) =
        fail(LoginIssue.Reason.SDK)

    override fun onSDKTokenUpdate(): AlicomFusionAuthToken? {
        // A flow is limited to eight minutes, shorter than the 15-minute
        // token's refresh window. Never spend another reservation silently.
        fail(LoginIssue.Reason.TIMEOUT)
        return null
    }

    override fun onVerifySuccess(proof: String?, node: String?, event: AlicomFusionEvent?) {
        if (proof.isNullOrBlank()) fail(LoginIssue.Reason.REJECTED) else verified.complete(proof)
    }

    override fun onVerifyFailed(event: AlicomFusionEvent?, node: String?) {
        // Allow the configured login scene to offer its SMS fallback.
        main.post {
            if (!verified.isCompleted) runCatching { sdk.continueSceneWithTemplateId(SCENE, false) }
                .onFailure { fail(LoginIssue.Reason.SDK) }
        }
    }

    override fun onHalfWayVerifySuccess(node: String?, mask: String?, event: AlicomFusionEvent?,
                                        result: HalfWayVerifyResult?) {
        // The login scene uses the final token only. No intermediate identity
        // may be used to create a session or change a phone binding.
        result?.verifyResult(false)
        fail(LoginIssue.Reason.REJECTED)
    }

    override fun onTemplateFinish(event: AlicomFusionEvent?) = fail(LoginIssue.Reason.CANCELLED)
    override fun onAuthEvent(event: AlicomFusionEvent?) = Unit
    override fun onVerifyInterrupt(event: AlicomFusionEvent?) = Unit
    override fun onGetPhoneNumberForVerification(node: String?, event: AlicomFusionEvent?) = ""
    fun dispose() {
        main.removeCallbacksAndMessages(null)
        ready.cancel()
        verified.cancel()
    }
}

// Created only from the affirmative sign-in button, never at application launch.
internal suspend fun authenticate(activity: ComponentActivity, repository: AccountRepository,
                                  verifying: () -> Unit): AccountStatus =
    carrierChallenge(activity, repository::start, verifying, repository::finish)

// Account closure uses a separate server challenge and can only return a
// short-lived ticket. The SDK proof is never used as a sign-in credential.
internal suspend fun <T> carrierChallenge(activity: ComponentActivity, start: () -> FusionStart,
    verifying: () -> Unit, finish: (FusionStart,String) -> T): T {
    if (BuildConfig.FUSION_SCHEME.isEmpty()) throw LoginIssue(LoginIssue.Reason.NOT_READY)
    if (!supportsFusion()) throw LoginIssue(LoginIssue.Reason.UNSUPPORTED)
    val flow = withContext(Dispatchers.IO) { start() }
    var sdk: AlicomFusionBusiness? = null
    var callback: Callbacks? = null
    var started = false
    var accepted = false
    try {
        AlicomFusionLog.setLogEnable(false)
        AlicomFusionBusiness.useSDKSupplyUMSDK(false, "ridge")
        val business = AlicomFusionBusiness()
        sdk = business
        val events = Callbacks(business)
        callback = events
        business.initWithToken(activity.applicationContext, BuildConfig.FUSION_SCHEME,
            AlicomFusionAuthToken().apply { authToken = flow.token })
        business.useSDKSupplyCaptchaModule(false)
        business.setAlicomFusionAuthCallBack(events)
        withTimeout(25_000) { events.ready.await() }
        if (!activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
            throw LoginIssue(LoginIssue.Reason.CANCELLED)
        started = true
        business.startSceneWithTemplateId(activity, SCENE)
        val proof = withTimeout(8 * 60_000L) { events.verified.await() }
        verifying()
        // Once verification starts, finish the server exchange and encrypted
        // local write as a unit, even if the Activity is recreated.
        val status = withContext(NonCancellable + Dispatchers.IO) { finish(flow, proof) }
        accepted = true
        return status
    } catch (_: TimeoutCancellationException) {
        throw LoginIssue(LoginIssue.Reason.TIMEOUT)
    } catch (e: CancellationException) {
        throw e
    } catch (e: IOException) {
        throw e
    } catch (_: LinkageError) {
        throw LoginIssue(LoginIssue.Reason.UNSUPPORTED)
    } catch (_: Exception) {
        throw LoginIssue(LoginIssue.Reason.SDK)
    } finally {
        callback?.dispose()
        if (started) {
            if (accepted) runCatching { sdk?.continueSceneWithTemplateId(SCENE, true) }
            runCatching { sdk?.stopSceneWithTemplateId(SCENE) }
        }
        runCatching { sdk?.destory() }
    }
}
