package com.stewstudio.app

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.stewstudio.app.auth.AccountManager
import com.stewstudio.app.auth.AndroidAccountStore
import com.stewstudio.app.auth.AndroidTokenStore
import com.stewstudio.app.auth.NetworkMonitor
import com.stewstudio.app.auth.OAuthSessionStore
import com.stewstudio.app.auth.RobloxAuthManager
import com.stewstudio.app.cloud.RobloxExperienceClient
import kotlinx.coroutines.launch

/**
 * Holds the sign-in objects so they survive activity recreation (rotation,
 * theme change), including a token exchange that is still running.
 */
class SessionViewModel(
    application: Application
) : AndroidViewModel(application) {

    val accountManager =
        AccountManager(
            accountStore = AndroidAccountStore(application),
            tokenStore = AndroidTokenStore(application)
        )

    val authManager =
        RobloxAuthManager(
            accountManager = accountManager,
            networkMonitor = NetworkMonitor(application),
            sessionStore = OAuthSessionStore(application)
        )

    val experienceClient =
        RobloxExperienceClient(
            accountManager,
            authManager
        )

    init {
        viewModelScope.launch {
            authManager.initialize()
        }
    }

    override fun onCleared() {
        authManager.dispose()
    }
}
