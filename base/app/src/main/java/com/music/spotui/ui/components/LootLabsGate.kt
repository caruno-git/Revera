package com.music.spotui.ui.components

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom

private const val LOOT_PREFS = "revera_lootlabs_gate"
private const val LOOT_PASSED_KEY = "passed_v1"
private const val LOOT_NONCE_KEY = "pending_nonce"
private const val LOOT_URL_KEY = "pending_loot_url_v2"
private const val LOOT_UNLOCK_URL = "https://caruno-git.github.io/Revera/unlock.html"
private const val LOOT_API_URL = "https://creators.lootlabs.gg/api/public/content_locker"
private const val LOOT_API_TOKEN = "85a7a25229d4524d967d2ea571bafdf0246771a5a5512d1b196af272c9fd131a"

object LootLabsGateController {
    private val _passed = MutableStateFlow(false)
    val passed: StateFlow<Boolean> = _passed.asStateFlow()

    @Volatile
    private var initialized = false

    fun init(context: Context) {
        if (initialized) return
        val prefs = context.applicationContext.getSharedPreferences(LOOT_PREFS, Context.MODE_PRIVATE)
        _passed.value = prefs.getBoolean(LOOT_PASSED_KEY, false)
        initialized = true
    }

    fun getOrCreateNonce(context: Context): String {
        val prefs = context.applicationContext.getSharedPreferences(LOOT_PREFS, Context.MODE_PRIVATE)
        val existing = prefs.getString(LOOT_NONCE_KEY, null)?.trim()
        if (!existing.isNullOrEmpty()) return existing
        val bytes = ByteArray(16)
        SecureRandom().nextBytes(bytes)
        val nonce = bytes.joinToString("") { "%02x".format(it) }
        prefs.edit().putString(LOOT_NONCE_KEY, nonce).remove(LOOT_URL_KEY).apply()
        return nonce
    }

    fun cachedLootUrl(context: Context, nonce: String): String? {
        val prefs = context.applicationContext.getSharedPreferences(LOOT_PREFS, Context.MODE_PRIVATE)
        if (prefs.getString(LOOT_NONCE_KEY, null)?.trim() != nonce) return null
        return prefs.getString(LOOT_URL_KEY, null)?.trim()?.takeIf { it.isNotEmpty() }
    }

    fun saveLootUrl(context: Context, nonce: String, url: String) {
        val prefs = context.applicationContext.getSharedPreferences(LOOT_PREFS, Context.MODE_PRIVATE)
        prefs.edit().putString(LOOT_NONCE_KEY, nonce).putString(LOOT_URL_KEY, url).apply()
    }

    /**
     * Handles `revera://unlock?nonce=<hex>` and `https://caruno-git.github.io/Revera/unlock.html?nonce=<hex>`.
     * Returns true for any unlock URI so MainActivity does not route it elsewhere.
     */
    fun handleIntent(context: Context, intent: Intent?): Boolean {
        val uri = intent?.data ?: return false
        val isCustom = uri.scheme == "revera" && uri.host == "unlock"
        val isHttps = uri.scheme == "https" &&
            uri.host == "caruno-git.github.io" &&
            uri.path?.startsWith("/Revera/unlock") == true
        if (!isCustom && !isHttps) return false
        val incoming = uri.getQueryParameter("nonce")?.trim().orEmpty()
        val prefs = context.applicationContext.getSharedPreferences(LOOT_PREFS, Context.MODE_PRIVATE)
        val expected = prefs.getString(LOOT_NONCE_KEY, null)?.trim().orEmpty()
        if (incoming.isNotEmpty() && expected.isNotEmpty() && incoming == expected) {
            prefs.edit()
                .putBoolean(LOOT_PASSED_KEY, true)
                .remove(LOOT_NONCE_KEY)
                .remove(LOOT_URL_KEY)
                .apply()
            _passed.value = true
            initialized = true
        }
        return true
    }
}

private sealed interface LootState {
    data object Loading : LootState
    data class Ready(val lootUrl: String) : LootState
    data object Failed : LootState
}

/**
 * One-time LootLabs Content Locker gate shown on first launch only.
 * Unlocks strictly when LootLabs redirects back to `revera://unlock?nonce=<pending_nonce>`.
 */
@Composable
fun LootLabsGate() {
    val context = LocalContext.current
    remember(context) {
        LootLabsGateController.init(context)
        true
    }
    val passed by LootLabsGateController.passed.collectAsState()
    if (passed) return

    var state by remember { mutableStateOf<LootState>(LootState.Loading) }
    var retryTick by remember { mutableIntStateOf(0) }
    var openedBrowser by remember { mutableStateOf(false) }
    var returnedIncomplete by remember { mutableStateOf(false) }

    LaunchedEffect(retryTick) {
        state = LootState.Loading
        val nonce = LootLabsGateController.getOrCreateNonce(context)
        val cached = LootLabsGateController.cachedLootUrl(context, nonce)
        if (cached != null) {
            state = LootState.Ready(cached)
            return@LaunchedEffect
        }
        val url = withContext(Dispatchers.IO) { createContentLocker(nonce) }
        if (url != null) {
            LootLabsGateController.saveLootUrl(context, nonce, url)
            state = LootState.Ready(url)
        } else {
            state = LootState.Failed
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME && openedBrowser && !LootLabsGateController.passed.value) {
                returnedIncomplete = true
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    BackHandler(enabled = !passed) {}

    AnimatedVisibility(
        visible = !passed,
        enter = fadeIn(),
        exit = fadeOut(),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xE60B0B10))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                ),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = Modifier
                    .padding(horizontal = 24.dp)
                    .widthIn(max = 360.dp)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .background(Color(0xFF16161F))
                    .padding(horizontal = 24.dp, vertical = 28.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    text = "Unlock Revera",
                    color = Color.White,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    text = "Complete one quick LootLabs step to unlock the app. You only need to do this once on first launch.",
                    color = Color(0xFFB4B4C6),
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                    textAlign = TextAlign.Center,
                )
                if (returnedIncomplete) {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = "Finish the LootLabs step in your browser. It will redirect you back to Revera automatically.",
                        color = Color(0xFFFFB74D),
                        fontSize = 13.sp,
                        textAlign = TextAlign.Center,
                    )
                }
                Spacer(Modifier.height(22.dp))
                when (val s = state) {
                    LootState.Loading -> {
                        CircularProgressIndicator(
                            color = Color(0xFF7C5CF3),
                            strokeWidth = 3.dp,
                            modifier = Modifier.size(32.dp),
                        )
                    }
                    is LootState.Ready -> {
                        val buttonBrush = remember {
                            Brush.linearGradient(
                                colors = listOf(Color(0xFF7C5CF3), Color(0xFF4A3BD9)),
                            )
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(buttonBrush)
                                .clickable {
                                    returnedIncomplete = false
                                    openedBrowser = true
                                    runCatching {
                                        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(s.lootUrl))
                                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                        context.startActivity(intent)
                                    }
                                }
                                .padding(vertical = 15.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "Continue",
                                color = Color.White,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }
                    LootState.Failed -> {
                        Text(
                            text = "Could not load verification. Check your connection and try again.",
                            color = Color(0xFFFF7A7A),
                            fontSize = 13.sp,
                            textAlign = TextAlign.Center,
                        )
                        Spacer(Modifier.height(14.dp))
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(Color(0xFF2B2B3B))
                                .clickable { retryTick++ }
                                .padding(vertical = 14.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "Retry",
                                color = Color.White,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun createContentLocker(nonce: String): String? = try {
    val payload = JSONObject()
        .put("title", "Unlock Revera")
        .put("url", "$LOOT_UNLOCK_URL?nonce=$nonce")
        .put("tier_id", 1)
        .put("number_of_tasks", 1)
        .put("theme", 1)
        .toString()
    val conn = (URL(LOOT_API_URL).openConnection() as HttpURLConnection).apply {
        requestMethod = "POST"
        connectTimeout = 8_000
        readTimeout = 8_000
        doOutput = true
        setRequestProperty("Authorization", "Bearer $LOOT_API_TOKEN")
        setRequestProperty("Content-Type", "application/json")
        setRequestProperty("Accept", "application/json")
    }
    try {
        conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
        if (conn.responseCode !in 200..299) return null
        val body = conn.inputStream.bufferedReader().use { it.readText() }
        val message = JSONObject(body).optJSONArray("message") ?: return null
        message.optJSONObject(0)?.optString("loot_url", "")?.trim()?.takeIf { it.isNotEmpty() }
    } finally {
        conn.disconnect()
    }
} catch (_: Exception) {
    null
}
