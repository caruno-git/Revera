package com.music.spotui.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.myspoti.engine.R
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.music.spotui.data.DataSaver
import com.music.spotui.data.NetworkStatus
import com.music.spotui.data.preferences.LiteGlassPref
import com.music.spotui.pass.PassReceiveDialog
import com.music.spotui.ui.immersive.Immersive
import com.music.spotui.ui.immersive.components.immersiveClickable
import com.music.spotui.ui.immersive.motion.ImmersiveMotion
import com.music.spotui.ui.immersive.shell.backdrop.BackdropSafeMode
import com.music.spotui.ui.immersive.shell.backdrop.evaluateLiteGlass
import com.music.spotui.ui.look.DemoShelf
import com.music.spotui.ui.look.DemoTile
import com.music.spotui.ui.look.rememberReduceMotion
import com.music.spotui.ui.theme.AppAccent
import com.music.spotui.ui.tv.Tv
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

private val PillShape = RoundedCornerShape(percent = 50)
private val TileShape = RoundedCornerShape(8.dp)

@Composable
fun WelcomeScreen(onLogin: () -> Unit) {
    val reduce = rememberReduceMotion()
    val parts = remember(reduce) { List(3) { Animatable(if (reduce) 1f else 0f) } }
    LaunchedEffect(reduce) {
        if (reduce) {
            parts.forEach { it.snapTo(1f) }
        } else {
            parts.forEachIndexed { index, anim ->
                launch {
                    delay(120L + index * 120L)
                    anim.animateTo(1f, tween(ImmersiveMotion.LONG_MS, easing = FastOutSlowInEasing))
                }
            }
        }
    }

    val context = LocalContext.current
    val tv = remember(context) { Tv.isTv(context) }
    val choosesAccount = Onboarding.welcomeChoosesAccount(tv)
    var passing by remember { mutableStateOf(false) }
    val page = Immersive.Page

    BoxWithConstraints(Modifier.fillMaxSize().background(page)) {
        val metrics = remember(maxWidth, maxHeight, tv) {
            WelcomeLayout.screenMetrics(maxWidth.value, maxHeight.value, tv)
        }
        val screenHeight = maxHeight

        if (metrics.splitHorizontal) {
            Row(Modifier.fillMaxSize()) {
                CoverWall(
                    reduce = reduce,
                    page = page,
                    fadeToEnd = true,
                    modifier = Modifier.weight(if (metrics.tightLandscape) 0.85f else 1f).fillMaxHeight(),
                )
                BoxWithConstraints(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .systemBarsPadding()
                        .imePadding(),
                ) {
                    val paneHeight = maxHeight
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .heightIn(min = paneHeight)
                            .padding(
                                horizontal = metrics.contentHorizontalPaddingDp.dp,
                                vertical = metrics.contentVerticalPaddingDp.dp,
                            ),
                    ) {
                        WelcomeContent(
                            parts = parts.map { it.value },
                            reduce = reduce,
                            compact = metrics.compact,
                            tightLandscape = metrics.tightLandscape,
                            tv = tv,
                            dialogOpen = passing,
                            choosesAccount = choosesAccount,
                            onLogin = onLogin,
                            onSignInWithDevice = { passing = true },
                        )
                    }
                }
            }
        } else {
            CoverWall(
                reduce = reduce,
                page = page,
                fadeToEnd = false,
                modifier = Modifier.fillMaxWidth().fillMaxHeight(if (metrics.compact) 0.5f else 0.62f),
            )
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Bottom,
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .heightIn(min = screenHeight)
                    .systemBarsPadding()
                    .imePadding()
                    .padding(
                        start = metrics.contentHorizontalPaddingDp.dp,
                        end = metrics.contentHorizontalPaddingDp.dp,
                        bottom = if (metrics.compact) 12.dp else 20.dp,
                    ),
            ) {
                WelcomeContent(
                    parts = parts.map { it.value },
                    reduce = reduce,
                    compact = metrics.compact,
                    tightLandscape = false,
                    tv = tv,
                    dialogOpen = passing,
                    choosesAccount = choosesAccount,
                    onLogin = onLogin,
                    onSignInWithDevice = { passing = true },
                )
            }
        }

        if (passing) PassReceiveDialog(onDismiss = { passing = false })
    }
}

/**
 * A slanted wall of album covers drifting in alternating columns, fading into the page.
 */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun CoverWall(
    reduce: Boolean,
    page: Color,
    fadeToEnd: Boolean,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lowRam = remember(context) { BackdropSafeMode.isLowRamDevice(context) }
    val liteActive = evaluateLiteGlass(LiteGlassPref.mode, lowRam, BackdropSafeMode.tripped).active
    val networkAvailable by NetworkStatus.available.collectAsState()
    val dataSaver = DataSaver.active
    val online = remember(context, networkAvailable, dataSaver) {
        !dataSaver && (networkAvailable ?: NetworkStatus.isOnline(context))
    }
    val spec = remember(liteActive, reduce, online, dataSaver) {
        WelcomeLayout.coverWallSpec(
            isLowRamOrLite = liteActive,
            reduceMotion = reduce,
            isOnline = online,
            dataSaverActive = dataSaver,
        )
    }

    var seconds by rememberSaveable { mutableFloatStateOf(0f) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(spec.animate, lifecycle) {
        if (!spec.animate) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            var last = 0L
            while (isActive) {
                withFrameNanos { now ->
                    if (last != 0L) seconds += (now - last) / 1_000_000_000f
                    last = now
                }
            }
        }
    }

    BoxWithConstraints(modifier.clipToBounds()) {
        val density = LocalDensity.current
        val columns = spec.columns
        val gap = 8.dp
        val span: Dp = if (maxWidth > maxHeight * 0.6f) maxWidth else maxHeight * 0.6f
        val tile = span * 1.45f / columns - gap
        val stepPx = with(density) { (tile + gap).toPx() }
        val cyclePx = stepPx * spec.coversPerColumn
        val tilesPerColumn = spec.coversPerColumn * spec.cycles

        Row(
            horizontalArrangement = Arrangement.spacedBy(gap),
            modifier = Modifier
                .align(Alignment.Center)
                .requiredWidth(tile * columns + gap * (columns - 1))
                .graphicsLayer { rotationZ = -12f },
        ) {
            repeat(columns) { col ->
                val speedPx = with(density) { (12 + col * 5).dp.toPx() }
                val up = col % 2 == 0
                Column(
                    verticalArrangement = Arrangement.spacedBy(gap),
                    modifier = Modifier
                        .wrapContentHeight(unbounded = true)
                        .graphicsLayer {
                            // Read here so the drift only redraws the layer, never recomposes.
                            translationY = WelcomeLayout.driftTranslationY(seconds, speedPx, cyclePx, moveUp = up)
                        },
                ) {
                    repeat(tilesPerColumn) { i ->
                        val slot = (i + col * 3) % spec.coversPerColumn
                        val url = WelcomeLayout.covers[(col * spec.coversPerColumn + slot) % WelcomeLayout.covers.size]
                        Box(Modifier.size(tile).clip(TileShape)) {
                            DemoTile(seed = (col * spec.coversPerColumn + slot) % DemoShelf.size, modifier = Modifier.matchParentSize())
                            if (spec.loadNetworkCovers) {
                                GlideImage(
                                    model = url,
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    requestBuilderTransform = {
                                        it.override(spec.decodePx).diskCacheStrategy(DiskCacheStrategy.AUTOMATIC)
                                    },
                                    modifier = Modifier.matchParentSize(),
                                )
                            }
                        }
                    }
                }
            }
        }

        val fade = if (fadeToEnd) {
            Brush.horizontalGradient(
                0.0f to page.copy(alpha = 0.30f),
                0.55f to page.copy(alpha = 0.55f),
                1.0f to page,
            )
        } else {
            Brush.verticalGradient(
                0.0f to page.copy(alpha = 0.60f),
                0.22f to page.copy(alpha = 0.25f),
                0.62f to page.copy(alpha = 0.55f),
                1.0f to page,
            )
        }
        Box(Modifier.matchParentSize().background(fade))
    }
}

@Composable
private fun WelcomeContent(
    parts: List<Float>,
    reduce: Boolean,
    compact: Boolean,
    tightLandscape: Boolean,
    tv: Boolean,
    dialogOpen: Boolean,
    choosesAccount: Boolean,
    onLogin: () -> Unit,
    onSignInWithDevice: () -> Unit,
) {
    fun Modifier.entrance(index: Int): Modifier = graphicsLayer {
        val progress = parts[index]
        alpha = progress
        translationY = if (reduce) 0f else (1f - progress) * 20.dp.toPx()
    }

    val logoBox = when {
        tightLandscape -> 38.dp
        compact -> 44.dp
        else -> 54.dp
    }
    val logoArt = when {
        tightLandscape -> 66.dp
        compact -> 76.dp
        else -> 94.dp
    }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.fillMaxWidth().widthIn(max = 440.dp),
    ) {
        // The launcher foreground carries the adaptive-icon safe zone: lay out only the mark itself.
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.size(logoBox).entrance(0),
        ) {
            Image(
                painter = painterResource(R.drawable.ic_launcher_foreground),
                contentDescription = stringResource(R.string.brand_name),
                modifier = Modifier.requiredSize(logoArt),
            )
        }
        Spacer(Modifier.height(if (tightLandscape) 10.dp else if (compact) 14.dp else 20.dp))
        Headline(compact = compact, tightLandscape = tightLandscape, reduce = reduce, modifier = Modifier.entrance(1))
        Spacer(Modifier.height(if (tightLandscape) 14.dp else if (compact) 20.dp else 32.dp))
        WelcomeActions(
            tv = tv,
            tightLandscape = tightLandscape,
            dialogOpen = dialogOpen,
            choosesAccount = choosesAccount,
            onLogin = onLogin,
            onSignInWithDevice = onSignInWithDevice,
            modifier = Modifier.entrance(2),
        )
    }
}

@Composable
private fun Headline(compact: Boolean, tightLandscape: Boolean, reduce: Boolean, modifier: Modifier = Modifier) {
    val features = listOf(
        stringResource(R.string.welcome_rotate_lyrics),
        stringResource(R.string.welcome_rotate_sources),
        stringResource(R.string.welcome_rotate_mix),
        stringResource(R.string.welcome_rotate_offline),
    )
    var index by remember { mutableIntStateOf(0) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(reduce, lifecycle) {
        if (reduce) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            delay(1_600)
            while (isActive) {
                delay(2_800)
                index = (index + 1) % features.size
            }
        }
    }

    val style = Immersive.LargeTitle.copy(
        color = Color.White,
        fontSize = if (tightLandscape) 22.sp else if (compact) 26.sp else 31.sp,
        lineHeight = if (tightLandscape) 27.sp else if (compact) 31.sp else 37.sp,
        letterSpacing = (-0.6).sp,
        fontWeight = FontWeight.Bold,
    )

    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = modifier) {
        Text(stringResource(R.string.welcome_lead), style = style, textAlign = TextAlign.Center)
        AnimatedContent(
            targetState = index,
            transitionSpec = {
                if (reduce) {
                    EnterTransition.None togetherWith ExitTransition.None
                } else {
                    (slideInVertically(tween(ImmersiveMotion.MEDIUM_MS, easing = FastOutSlowInEasing)) { it / 3 } +
                        fadeIn(tween(ImmersiveMotion.MEDIUM_MS))) togetherWith
                        (slideOutVertically(tween(ImmersiveMotion.MEDIUM_MS, easing = FastOutSlowInEasing)) { -it / 3 } +
                            fadeOut(tween(ImmersiveMotion.FADE_MS)))
                }
            },
            label = "welcomeFeature",
        ) { current ->
            // Two lines reserved so a longer feature never pushes the buttons around.
            Text(
                text = features[current],
                style = style,
                textAlign = TextAlign.Center,
                minLines = 2,
                maxLines = 2,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun WelcomeActions(
    tv: Boolean,
    tightLandscape: Boolean,
    dialogOpen: Boolean,
    choosesAccount: Boolean,
    onLogin: () -> Unit,
    onSignInWithDevice: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val primaryFocus = remember { FocusRequester() }
    val secondaryFocus = remember { FocusRequester() }
    var primaryFocused by remember { mutableStateOf(false) }
    var secondaryFocused by remember { mutableStateOf(false) }

    // TV remotes need an initial focus target and focus restoration after closing PassReceiveDialog.
    LaunchedEffect(tv, dialogOpen) {
        if (!tv || dialogOpen) return@LaunchedEffect
        delay(180)
        runCatching { primaryFocus.requestFocus() }
    }

    val accent = AppAccent
    // Luminance 0.179 is the WCAG crossover: the ink keeps >= 4.5:1 on any accent the user picks.
    val ink = if (accent.luminance() >= 0.179f) Color.Black else Color.White
    val pillMinHeight = if (tightLandscape) 46.dp else 52.dp
    val pillVertPad = if (tightLandscape) 11.dp else 15.dp

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(if (tightLandscape) 8.dp else 12.dp),
        modifier = modifier.fillMaxWidth(),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = pillMinHeight)
                .graphicsLayer {
                    val s = if (tv && primaryFocused) 1.03f else 1f
                    scaleX = s
                    scaleY = s
                }
                .focusRequester(primaryFocus)
                .then(
                    if (tv && !dialogOpen) {
                        Modifier.focusProperties {
                            down = secondaryFocus
                            up = FocusRequester.Cancel
                            left = FocusRequester.Cancel
                            right = FocusRequester.Cancel
                        }
                    } else {
                        Modifier
                    },
                )
                .onFocusChanged { primaryFocused = it.isFocused }
                .immersiveClickable(onClick = onLogin)
                .clip(PillShape)
                .background(accent)
                .then(if (primaryFocused) Modifier.border(2.5.dp, Color.White, PillShape) else Modifier)
                .padding(horizontal = 24.dp, vertical = pillVertPad),
        ) {
            Text(
                text = stringResource(if (choosesAccount) R.string.welcome_start else R.string.welcome_login),
                style = Immersive.BodyStrong.copy(color = ink, fontWeight = FontWeight.Bold, fontSize = 16.sp),
                textAlign = TextAlign.Center,
            )
        }

        // It needs both on one Wi-Fi network, which a car and a phone rarely share.
        if (!com.music.spotui.ui.car.inCar()) Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = pillMinHeight)
                .graphicsLayer {
                    val s = if (tv && secondaryFocused) 1.03f else 1f
                    scaleX = s
                    scaleY = s
                }
                .focusRequester(secondaryFocus)
                .then(
                    if (tv && !dialogOpen) {
                        Modifier.focusProperties {
                            up = primaryFocus
                            down = FocusRequester.Cancel
                            left = FocusRequester.Cancel
                            right = FocusRequester.Cancel
                        }
                    } else {
                        Modifier
                    },
                )
                .onFocusChanged { secondaryFocused = it.isFocused }
                .immersiveClickable(onClick = onSignInWithDevice)
                .clip(PillShape)
                .border(
                    width = if (secondaryFocused) 2.5.dp else 1.dp,
                    color = if (secondaryFocused) Color.White else Color.White.copy(alpha = 0.45f),
                    shape = PillShape,
                )
                .padding(horizontal = 24.dp, vertical = pillVertPad - 1.dp),
        ) {
            Text(
                text = stringResource(R.string.pass_sign_in_with_device),
                style = Immersive.BodyStrong.copy(color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp),
                textAlign = TextAlign.Center,
            )
        }

        if (!choosesAccount) {
            Text(
                text = stringResource(R.string.welcome_privacy),
                style = Immersive.Caption.copy(color = Color.White.copy(alpha = 0.62f), fontSize = 12.sp, lineHeight = 17.sp),
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 4.dp, start = 8.dp, end = 8.dp),
            )
        }
    }
}

// Retained for SetupScreen's Classic look backdrop.
@Composable
internal fun Glow(modifier: Modifier = Modifier, alpha: Float = 0.30f) {
    val reduce = rememberReduceMotion()
    val phase = if (reduce) 0f else {
        val transition = rememberInfiniteTransition(label = "glow")
        val value by transition.animateFloat(
            initialValue = 0f,
            targetValue = (2 * PI).toFloat(),
            animationSpec = infiniteRepeatable(tween(16_000, easing = LinearEasing)),
            label = "phase",
        )
        value
    }
    Canvas(modifier) {
        val center = Offset(size.width * (0.5f + 0.12f * sin(phase)), size.height * (0.30f + 0.05f * cos(phase)))
        val radius = size.width * 1.05f
        drawCircle(Brush.radialGradient(listOf(AppAccent.copy(alpha = alpha), Color.Transparent), center, radius), radius, center)
    }
}
