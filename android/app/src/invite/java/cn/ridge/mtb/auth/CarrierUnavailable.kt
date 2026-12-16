@file:Suppress("UNUSED_PARAMETER")

package cn.ridge.mtb

import androidx.activity.ComponentActivity

// No SDK, carrier callbacks, SMS provider or fallback sign-in on the invite build.
internal fun supportsFusion() = false

internal suspend fun authenticate(activity: ComponentActivity, repository: AccountRepository,
                                  verifying: () -> Unit): AccountStatus =
    throw LoginIssue(LoginIssue.Reason.UNSUPPORTED)

internal suspend fun <T> carrierChallenge(activity: ComponentActivity, start: () -> FusionStart,
    verifying: () -> Unit, finish: (FusionStart,String) -> T): T =
    throw LoginIssue(LoginIssue.Reason.UNSUPPORTED)
