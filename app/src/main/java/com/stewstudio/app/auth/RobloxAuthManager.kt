package com.stewstudio.app.auth

import android.net.Uri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.MediaType.Companion.toMediaType
import org.json.JSONObject
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import android.util.Base64
import kotlinx.coroutines.cancel
import okhttp3.RequestBody.Companion.toRequestBody

class RobloxAuthManager(
    private val accountManager: AccountManager,
    private val networkMonitor: NetworkMonitor,
    private val sessionStore: OAuthSessionStore
) {

    private val scope =
        CoroutineScope(
            Dispatchers.Main.immediate
        )

    private var networkJob: Job? = null

    private val httpClient =
        OkHttpClient.Builder()
            .build()

    private val _state =
        MutableStateFlow<AuthState>(
            AuthState.Loading
        )

    val state: StateFlow<AuthState> =
        _state.asStateFlow()

    private val _loginError =
        MutableStateFlow<String?>(null)

    val loginError: StateFlow<String?> =
        _loginError.asStateFlow()

    suspend fun initialize() {

        try {

            if (!networkMonitor.isOnline()) {

                _state.value =
                    AuthState.LoggedIn(
                        OfflineAccount.user
                    )

                startNetworkMonitoring()

                return
            }

            accountManager.load()

            val account =
                accountManager.activeAccount.value

            if (account == null) {

                _state.value =
                    AuthState.LoggedOut

            } else {

                _state.value =
                    AuthState.LoggedIn(account)
            }

            startNetworkMonitoring()

        } catch (_: Exception) {

            _state.value =
                AuthState.LoggedIn(
                    OfflineAccount.user
                )

            startNetworkMonitoring()
        }
    }

    fun beginLogin(
        openBrowser: (String) -> Unit
    ) {

        _loginError.value = null

        if (!networkMonitor.isOnline()) {
            _loginError.value =
                "You're offline. Check your connection and try again."
            return
        }

        val codeVerifier =
            generateCodeVerifier()

        val codeChallenge =
            generateCodeChallenge(
                codeVerifier
            )

        val state =
            generateRandomValue()

        sessionStore.save(
            state = state,
            codeVerifier = codeVerifier
        )

        val uri =
            Uri.parse(
                OAuthConfig.AUTHORIZATION_URL
            ).buildUpon()
                .appendQueryParameter(
                    "client_id",
                    OAuthConfig.CLIENT_ID
                )
                .appendQueryParameter(
                    "redirect_uri",
                    OAuthConfig.REDIRECT_URI
                )
                .appendQueryParameter(
                    "scope",
                    OAuthConfig.SCOPE
                )
                .appendQueryParameter(
                    "response_type",
                    "code"
                )
                .appendQueryParameter(
                    "state",
                    state
                )
                .appendQueryParameter(
                    "code_challenge",
                    codeChallenge
                )
                .appendQueryParameter(
                    "code_challenge_method",
                    "S256"
                )
                .build()

        openBrowser(
            uri.toString()
        )
    }

    fun handleOAuthCallback(
        uri: Uri
    ) {

        scope.launch {

            try {

                val returnedState =
                    uri.getQueryParameter(
                        "state"
                    )

                val expectedState =
                    sessionStore.getState()

                if (
                    returnedState.isNullOrBlank() ||
                    expectedState.isNullOrBlank() ||
                    returnedState != expectedState
                ) {

                    _loginError.value =
                        "Sign-in expired. Please try again."

                    sessionStore.clear()

                    _state.value =
                        AuthState.LoggedOut

                    return@launch
                }

                val error =
                    uri.getQueryParameter(
                        "error"
                    )

                if (!error.isNullOrBlank()) {

                    _loginError.value =
                        "Roblox sign-in was cancelled or refused."

                    sessionStore.clear()

                    _state.value =
                        AuthState.LoggedOut

                    return@launch
                }

                val code =
                    uri.getQueryParameter(
                        "code"
                    )

                if (code.isNullOrBlank()) {

                    _loginError.value =
                        "Sign-in failed. Please try again."

                    sessionStore.clear()

                    _state.value =
                        AuthState.LoggedOut

                    return@launch
                }

                val codeVerifier =
                    sessionStore.getCodeVerifier()

                if (
                    codeVerifier.isNullOrBlank()
                ) {

                    _loginError.value =
                        "Sign-in failed. Please try again."

                    sessionStore.clear()

                    _state.value =
                        AuthState.LoggedOut

                    return@launch
                }

                val tokenResult =
                    exchangeCode(
                        code = code,
                        codeVerifier = codeVerifier
                    )

                if (tokenResult.isFailure) {

                    _loginError.value =
                        if (tokenResult.exceptionOrNull() is IOException) {
                            "Couldn't reach the sign-in server. Please try again later."
                        } else {
                            "Sign-in failed. Please try again."
                        }

                    sessionStore.clear()

                    _state.value =
                        AuthState.LoggedOut

                    return@launch
                }

                val tokens =
                    tokenResult.getOrThrow()

                val userResult =
                    getUserInfo(
                        tokens.accessToken
                    )

                if (userResult.isFailure) {

                    _loginError.value =
                        "Couldn't load your Roblox profile. Please try again."

                    sessionStore.clear()

                    _state.value =
                        AuthState.LoggedOut

                    return@launch
                }

                val user =
                    userResult.getOrThrow()

                // Tokens first: the token store ignores an active
                // account it has no tokens for.
                accountManager.saveTokens(
                    accountId = user.id,
                    accessToken = tokens.accessToken,
                    refreshToken = tokens.refreshToken,
                    expiresAt = tokens.expiresAt
                )

                accountManager.addAccount(
                    user
                )

                sessionStore.clear()

                _state.value =
                    AuthState.LoggedIn(user)

            } catch (_: Exception) {

                _loginError.value =
                    "Sign-in failed. Please try again."

                sessionStore.clear()

                _state.value =
                    AuthState.LoggedOut
            }
        }
    }

    private suspend fun exchangeCode(
        code: String,
        codeVerifier: String
    ): Result<OAuthTokens> {

        return withContext(
            Dispatchers.IO
        ) {

            try {

                val jsonBody =
                    JSONObject().apply {
                        put("code", code)
                        put("codeVerifier", codeVerifier)
                    }

                val body =
                    jsonBody.toString()
                        .toRequestBody("application/json".toMediaType())

                val request =
                    Request.Builder()
                        .url(
                            OAuthConfig.TOKEN_URL
                        )
                        .post(body)
                        .header(
                            "Accept",
                            "application/json"
                        )
                        .header(
                            "Content-Type",
                            "application/json"
                        )
                        .build()

                httpClient
                    .newCall(request)
                    .execute()
                    .use { response ->

                        val responseBody =
                            response.body?.string()
                                ?: ""

                        if (!response.isSuccessful) {
                            val message =
                                "Token request failed: ${response.code} $responseBody"

                            return@withContext Result.failure(
                                if (response.code >= 500) {
                                    IOException(message)
                                } else {
                                    IllegalStateException(message)
                                }
                            )
                        }

                        val json =
                            JSONObject(
                                responseBody
                            )

                        val accessToken =
                            json.getString(
                                "access_token"
                            )

                        val refreshToken =
                            if (
                                json.has(
                                    "refresh_token"
                                ) &&
                                !json.isNull("refresh_token")
                            ) {
                                json.getString(
                                    "refresh_token"
                                )
                            } else {
                                null
                            }

                        val expiresIn =
                            json.optLong(
                                "expires_in",
                                900L
                            )

                        Result.success(
                            OAuthTokens(
                                accessToken =
                                    accessToken,
                                refreshToken =
                                    refreshToken,
                                expiresAt =
                                    System.currentTimeMillis() +
                                            expiresIn * 1000L
                            )
                        )
                    }

            } catch (exception: Exception) {

                Result.failure(
                    exception
                )
            }
        }
    }

    private suspend fun getUserInfo(
        accessToken: String
    ): Result<RobloxUser> {

        return withContext(
            Dispatchers.IO
        ) {

            try {

                val request =
                    Request.Builder()
                        .url(
                            OAuthConfig.USERINFO_URL
                        )
                        .get()
                        .header(
                            "Authorization",
                            "Bearer $accessToken"
                        )
                        .header(
                            "Accept",
                            "application/json"
                        )
                        .build()

                httpClient
                    .newCall(request)
                    .execute()
                    .use { response ->

                        val body =
                            response.body?.string()
                                ?: ""

                        if (!response.isSuccessful) {
                            return@withContext Result.failure(
                                IllegalStateException(
                                    "User info request failed: ${response.code} $body"
                                )
                            )
                        }

                        val json =
                            JSONObject(body)

                        val id =
                            json.getString(
                                "sub"
                            ).toLong()

                        val name =
                            json.optString(
                                "preferred_username"
                            )

                        val displayName =
                            json.optString(
                                "name",
                                name
                            )

                        val pictureUrl =
                            if (json.has("picture") && !json.isNull("picture")) {
                                json.getString(
                                    "picture"
                                )
                            } else {
                                null
                            }

                        Result.success(
                            RobloxUser(
                                id = id,
                                name = name,
                                displayName =
                                    displayName,
                                pictureUrl = pictureUrl
                            )
                        )
                    }

            } catch (exception: Exception) {

                Result.failure(
                    exception
                )
            }
        }
    }

    suspend fun getValidAccessToken(
        accountId: Long
    ): Result<String> {

        val accessToken =
            accountManager.getAccessToken(accountId)
                ?: return Result.failure(
                    IllegalStateException(
                        "Not authenticated"
                    )
                )

        val expiresAt =
            accountManager.getExpiresAt(accountId)
                ?: 0L

        if (
            expiresAt > System.currentTimeMillis() + 60_000L
        ) {
            return Result.success(accessToken)
        }

        val refreshToken =
            accountManager.getRefreshToken(accountId)
                ?: return Result.failure(
                    IllegalStateException(
                        "No refresh token available"
                    )
                )

        return refreshAccessToken(
            accountId = accountId,
            refreshToken = refreshToken
        )
    }

    private suspend fun refreshAccessToken(
        accountId: Long,
        refreshToken: String
    ): Result<String> {

        return withContext(
            Dispatchers.IO
        ) {

            try {

                val jsonBody =
                    JSONObject().apply {
                        put(
                            "refreshToken",
                            refreshToken
                        )
                    }

                val body =
                    jsonBody.toString()
                        .toRequestBody(
                            "application/json".toMediaType()
                        )

                val request =
                    Request.Builder()
                        .url(
                            "https://api.stewstudio.app/oauth/refresh"
                        )
                        .post(body)
                        .header(
                            "Accept",
                            "application/json"
                        )
                        .header(
                            "Content-Type",
                            "application/json"
                        )
                        .build()

                httpClient
                    .newCall(request)
                    .execute()
                    .use { response ->

                        val responseBody =
                            response.body?.string()
                                ?: ""

                        if (!response.isSuccessful) {

                            return@withContext Result.failure(
                                IllegalStateException(
                                    "Token refresh failed: " +
                                            "${response.code} $responseBody"
                                )
                            )
                        }

                        val json =
                            JSONObject(
                                responseBody
                            )

                        val newAccessToken =
                            json.getString(
                                "access_token"
                            )

                        val newRefreshToken =
                            if (
                                json.has("refresh_token") &&
                                !json.isNull("refresh_token")
                            ) {
                                json.getString(
                                    "refresh_token"
                                )
                            } else {
                                refreshToken
                            }

                        val expiresIn =
                            json.optLong(
                                "expires_in",
                                900L
                            )

                        val expiresAt =
                            System.currentTimeMillis() +
                                    expiresIn * 1000L

                        accountManager.saveTokens(
                            accountId = accountId,
                            accessToken = newAccessToken,
                            refreshToken = newRefreshToken,
                            expiresAt = expiresAt
                        )

                        Result.success(
                            newAccessToken
                        )
                    }

            } catch (exception: Exception) {

                Result.failure(
                    exception
                )
            }
        }
    }

    private fun generateRandomValue(): String {

        val bytes =
            ByteArray(32)

        SecureRandom().nextBytes(
            bytes
        )

        return Base64.encodeToString(
            bytes,
            Base64.URL_SAFE or
                    Base64.NO_WRAP or
                    Base64.NO_PADDING
        )
    }

    private fun generateCodeVerifier(): String {
        return generateRandomValue()
    }

    private fun generateCodeChallenge(
        verifier: String
    ): String {

        val digest =
            MessageDigest.getInstance(
                "SHA-256"
            )

        val hash =
            digest.digest(
                verifier.toByteArray(
                    Charsets.US_ASCII
                )
            )

        return Base64.encodeToString(
            hash,
            Base64.URL_SAFE or
                    Base64.NO_WRAP or
                    Base64.NO_PADDING
        )
    }

    suspend fun login(
        user: RobloxUser
    ) {

        accountManager.addAccount(
            user
        )

        _state.value =
            AuthState.LoggedIn(user)
    }

    suspend fun switchAccount(
        accountId: Long
    ) {

        if (
            accountId ==
            OfflineAccount.user.id
        ) {
            return
        }

        accountManager.setActiveAccount(
            accountId
        )

        val account =
            accountManager.activeAccount.value

        if (account != null) {

            _state.value =
                AuthState.LoggedIn(account)
        }
    }

    fun logout() {
        _loginError.value = null

        scope.launch {
            val account =
                accountManager.activeAccount.value

            if (account != null) {
                accountManager.removeAccount(
                    account.id
                )
            }

            val next =
                accountManager.activeAccount.value

            if (next == null) {
                _state.value =
                    AuthState.LoggedOut
            } else if (
                (_state.value as? AuthState.LoggedIn)?.user?.id !=
                OfflineAccount.user.id
            ) {
                _state.value =
                    AuthState.LoggedIn(next)
            }
        }
    }

    private fun startNetworkMonitoring() {

        networkJob?.cancel()

        networkJob =
            scope.launch {

                networkMonitor.observe()
                    .collect { online ->

                        handleNetworkChange(
                            online
                        )
                    }
            }
    }

    private suspend fun handleNetworkChange(
        online: Boolean
    ) {

        val current =
            _state.value

        if (!online) {

            if (
                current is AuthState.LoggedIn &&
                current.user.id ==
                OfflineAccount.user.id
            ) {
                return
            }

            _state.value =
                AuthState.LoggedIn(
                    OfflineAccount.user
                )

            return
        }

        if (
            current is AuthState.LoggedIn &&
            current.user.id ==
            OfflineAccount.user.id
        ) {

            // load() restores the persisted active account.
            accountManager.load()

            val account =
                accountManager.activeAccount.value

            if (account != null) {

                _state.value =
                    AuthState.LoggedIn(account)

            } else {

                _state.value =
                    AuthState.LoggedOut
            }
        }
    }

    fun dispose() {
        networkJob?.cancel()
        scope.cancel()
    }
}

private data class OAuthTokens(
    val accessToken: String,
    val refreshToken: String?,
    val expiresAt: Long
)