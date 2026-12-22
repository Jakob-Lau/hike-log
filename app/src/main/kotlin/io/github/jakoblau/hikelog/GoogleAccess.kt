package io.github.jakoblau.hikelog

import android.content.Context
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Tasks
import java.util.concurrent.ExecutionException

/** Sign-in with Google. The app can only reach files that the user picked for it. */
object GoogleAccess {
    private val FILES_PICKED_BY_USER = Scope("https://www.googleapis.com/auth/drive.file")
    private const val SPREADSHEET = "application/vnd.google-apps.spreadsheet"
    const val PICKED_FILES = "picked_file_ids"

    /** Lets the user choose an account and then a spreadsheet in Google's file picker. */
    fun pickerRequest(): AuthorizationRequest = AuthorizationRequest.builder()
        .setRequestedScopes(listOf(FILES_PICKED_BY_USER))
        .setOptOutIncludingGrantedScopes(true)
        .setPrompt(AuthorizationRequest.Prompt.CONSENT or AuthorizationRequest.Prompt.SELECT_ACCOUNT)
        .addResourceParameter(AuthorizationRequest.ResourceParameter.PICKER_OAUTH_TRIGGER, "true")
        .addResourceParameter(AuthorizationRequest.ResourceParameter.PICKER_MIMETYPES, SPREADSHEET)
        .build()

    fun api(context: Context, store: HikeStore) =
        SheetsApi(store.spreadsheetId, accessToken = { accessToken(context) }, onTokenRejected = { forget(context, it) })

    /** Gets a token without any interaction. Blocks, so it must not run on the main thread. */
    private fun accessToken(context: Context): String {
        val request = AuthorizationRequest.builder().setRequestedScopes(listOf(FILES_PICKED_BY_USER)).build()
        val result = try {
            Tasks.await(Identity.getAuthorizationClient(context).authorize(request))
        } catch (e: ExecutionException) {
            throw SheetsException(explain(e.cause), retry = isTemporary(e.cause))
        }
        return result.accessToken?.takeUnless { result.hasResolution() }
            ?: throw SheetsException("Google asks you to sign in again. Choose the spreadsheet again in the settings.", retry = false)
    }

    private fun forget(context: Context, token: String) {
        runCatching { Tasks.await(Identity.getAuthorizationClient(context).clearToken(ClearTokenRequest.builder().setToken(token).build())) }
    }

    fun explain(error: Throwable?): String = when ((error as? ApiException)?.statusCode) {
        CommonStatusCodes.NETWORK_ERROR, CommonStatusCodes.TIMEOUT -> "No connection, or Google can't be reached."
        CommonStatusCodes.CANCELED -> "The sign-in was cancelled."
        CommonStatusCodes.DEVELOPER_ERROR -> "Google doesn't know this app yet. Check the package name and SHA-1 in the Google Cloud project."
        else -> "The Google sign-in failed: ${error?.message ?: "unknown error"}"
    }

    private fun isTemporary(error: Throwable?): Boolean = (error as? ApiException)?.statusCode in
        setOf(CommonStatusCodes.NETWORK_ERROR, CommonStatusCodes.TIMEOUT, CommonStatusCodes.INTERNAL_ERROR, CommonStatusCodes.INTERRUPTED)
}
