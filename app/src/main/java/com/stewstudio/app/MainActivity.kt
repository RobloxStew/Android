package com.stewstudio.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.stewstudio.app.auth.AuthState
import com.stewstudio.app.ui.home.HomeScreen
import com.stewstudio.app.ui.login.LoginScreen
import com.stewstudio.app.ui.theme.StewTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val session: SessionViewModel by viewModels()

    override fun onCreate(
        savedInstanceState: Bundle?
    ) {
        super.onCreate(savedInstanceState)

        enableEdgeToEdge()

        val accountManager = session.accountManager
        val authManager = session.authManager
        val experienceClient = session.experienceClient

        // Only a fresh launch carries a new callback. A recreated activity, or
        // one reopened from Recents, still holds the old, already used one.
        if (
            savedInstanceState == null &&
            intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0
        ) {
            handleOAuthIntent(intent)
        }

        setContent {
            StewTheme {

                val state by
                authManager.state.collectAsState()

                val accounts by
                accountManager.accounts.collectAsState()

                val activeAccount by
                accountManager.activeAccount.collectAsState()

                val loginError by
                authManager.loginError.collectAsState()

                when (val current = state) {

                    AuthState.Loading -> {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(
                                    Color(0xFF191A1C)
                                ),
                            horizontalAlignment =
                                Alignment.CenterHorizontally,
                            verticalArrangement =
                                Arrangement.Center
                        ) {
                            CircularProgressIndicator()

                            Spacer(
                                modifier =
                                    Modifier.height(16.dp)
                            )

                            Text(
                                text = "Starting Stew...",
                                color = Color.White
                            )
                        }
                    }

                    AuthState.LoggedOut -> {
                        LoginScreen(
                            errorMessage = loginError,
                            onLogin = {
                                authManager.beginLogin { url ->

                                    val intent =
                                        Intent(
                                            Intent.ACTION_VIEW,
                                            Uri.parse(url)
                                        )

                                    startActivity(intent)
                                }
                            }
                        )
                    }

                    is AuthState.LoggedIn -> {
                        HomeScreen(
                            user = activeAccount ?: current.user,
                            accounts = accounts,
                            experienceClient = experienceClient,

                            onLogout = {
                                authManager.logout()
                            },

                            onAddAccount = {
                                authManager.beginLogin { url ->

                                    val intent =
                                        Intent(
                                            Intent.ACTION_VIEW,
                                            Uri.parse(url)
                                        )

                                    startActivity(intent)
                                }
                            },

                            onSwitchAccount = { accountId ->
                                lifecycleScope.launch {
                                    accountManager.setActiveAccount(accountId)
                                }
                            }
                        )
                    }
                    }
                }
        }
    }

    override fun onNewIntent(
        intent: Intent
    ) {
        super.onNewIntent(intent)

        setIntent(intent)

        handleOAuthIntent(intent)
    }

    private fun handleOAuthIntent(
        intent: Intent
    ) {
        val uri = intent.data ?: return

        if (
            uri.scheme == "stew" &&
            uri.host == "oauth" &&
            uri.path == "/callback"
        ) {
            session.authManager.handleOAuthCallback(uri)
        }
    }
}