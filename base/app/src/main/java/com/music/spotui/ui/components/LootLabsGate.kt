package com.music.spotui.ui.components

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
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
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

private const val LOOT_PREFS = "revera_lootlabs_gate"
private const val LOOT_PASSED_KEY = "passed_v1"
private const val RT_DOMAIN = "lootapp.ai"
private const val TID = "1740833"
private const val MIN_AWAY_MS = 5_000L

private sealed interface LootState {
    data object Loading : LootState
    data class Ready(val ptrUrl: String) : LootState
    data object Failed : LootState
}

/**
 * One-time LootLabs gate shown on first launch only. Blocks interaction and hardware back
 * until the user opens the LootLabs link and completes it, or LootLabs responds 204 (no offer).
 */
@Composable
fun LootLabsGate() {
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences(LOOT_PREFS, Context.MODE_PRIVATE) }
    var passed by remember { mutableStateOf(prefs.getBoolean(LOOT_PASSED_KEY, false)) }
    if (passed) return

    var state by remember { mutableStateOf<LootState>(LootState.Loading) }
    var retryTick by remember { mutableIntStateOf(0) }
    var openedAtMs by remember { mutableLongStateOf(0L) }
    var returnedEarly by remember { mutableStateOf(false) }

    fun markPassed() {
        prefs.edit().putBoolean(LOOT_PASSED_KEY, true).apply()
        passed = true
    }

    LaunchedEffect(retryTick) {
        state = LootState.Loading
        val result = withContext(Dispatchers.IO) { fetchLootOffer() }
        when (result) {
            is FetchResult.NoAd -> markPassed()
            is FetchResult.Offer -> state = LootState.Ready(result.url)
            is FetchResult.Error -> state = LootState.Failed
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME && openedAtMs > 0L && !passed) {
                val awayMs = SystemClock.elapsedRealtime() - openedAtMs
                if (awayMs >= MIN_AWAY_MS) {
                    markPassed()
                } else {
                    openedAtMs = 0L
                    returnedEarly = true
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Block hardware back while the gate is active.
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
                if (returnedEarly) {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = "Finish the step in your browser, then return to Revera.",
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
                                    returnedEarly = false
                                    openedAtMs = SystemClock.elapsedRealtime()
                                    runCatching {
                                        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(s.ptrUrl))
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

private sealed interface FetchResult {
    data object NoAd : FetchResult
    data class Offer(val url: String) : FetchResult
    data object Error : FetchResult
}

private fun fetchLootOffer(): FetchResult = try {
    val conn = (URL("https://$RT_DOMAIN/inapp?tid=$TID").openConnection() as HttpURLConnection).apply {
        requestMethod = "GET"
        connectTimeout = 5_000
        readTimeout = 5_000
    }
    try {
        when (conn.responseCode) {
            204 -> FetchResult.NoAd
            200 -> {
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                val ptr = JSONObject(body).optString("ptr", "").trim()
                if (ptr.isEmpty()) {
                    FetchResult.NoAd
                } else {
                    val fullUrl = if (ptr.startsWith("//")) "https:$ptr" else ptr
                    FetchResult.Offer(fullUrl)
                }
            }
            else -> FetchResult.Error
        }
    } finally {
        conn.disconnect()
    }
} catch (_: Exception) {
    FetchResult.Error
}
