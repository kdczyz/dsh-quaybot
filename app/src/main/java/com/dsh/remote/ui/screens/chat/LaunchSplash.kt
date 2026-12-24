package com.dsh.remote.ui.screens.chat

import android.content.Intent
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlin.random.Random

/**
 * QuayBot 冷启动品牌画面。
 *
 * 构图参考「深炭黑留白 + 中央 bot 脸 + 底部衬线字标」：
 *  - 中央按内置 bot 画廊顺序轮换全部形象，每个形象停留 1 秒；
 *  - 形象使用 bot 形象模块的毛绒材质（plush），每个 bot 使用 Image-bot 内置调色板
 *    （`paletteFor(id)` 的确定性映射：coral / indigo / teal / obsidian / cobalt …）；
 *  - 每个 bot 每次启动随机抽一套动作状态、表情和轻微 3D 朝向，不开启轨道粒子 / 角标 / 状态粒子；
 *  - 启动画面只跟随 App 启动时间：App 一就绪就立刻淡出，未播完的槽位直接跳过；
 *    最长播放到内置 bot 全部轮完（7.38s），之后自动退场；没有手动跳过入口。
 *
 * 启动画面只覆盖在 App 之上，不阻塞 [com.dsh.remote.ui.screens.GatewayApp] 的加载；
 * 系统关闭动画（开发者选项 / 无障碍减弱动态效果）时只保留透明度变化，不做缩放和位移。
 */
internal val LaunchSplashBgLight = Color(0xFF191919)
internal val LaunchSplashBgDark = Color(0xFF000000)
internal val LaunchSplashInk = Color(0xFFF4F1EA)
internal val LaunchSplashAccent = Color(0xFFFF6A1A)

/** 深色模式跟随 App 的纯黑画布底，浅色模式保持参考图的深炭黑。 */
internal fun launchSplashBg(isLight: Boolean): Color =
    if (isLight) LaunchSplashBgLight else LaunchSplashBgDark

/** 从桌面图标启动（冷启动或热启动）；最近任务返回、通知、深链都不算。 */
internal fun isLauncherLaunchIntent(action: String?, flags: Int): Boolean =
    action == Intent.ACTION_MAIN &&
        (flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) == 0

/**
 * 与 Image-bot `src/app/main.ts` 的 `paletteFor(def)` 完全一致：
 * 对 avatar id 做 32 位 FNV-1a，再取 12 套内置色板之一。
 * 这样启动页每个内置 bot 的颜色就是它在 Image-bot 里的内置颜色。
 */
internal fun launchPaletteFor(avatarId: String): BotPalette {
    var h = 2166136261L
    for (ch in avatarId) {
        h = ((h xor ch.code.toLong()) * 16777619L) and 0xFFFFFFFFL
    }
    return PALETTES[(h % PALETTES.size).toInt()]
}

/** 启动页基础偏好：毛绒材质、无粒子、无角标；具体形象/颜色由槽位脚本覆盖。 */
internal val LaunchSplashAvatarPrefs = BotAvatarPrefs(
    avatarId = BotAvatarCatalog.DEFAULT_ID,
    color = launchPaletteFor(BotAvatarCatalog.DEFAULT_ID).base,
    eyeColor = launchPaletteFor(BotAvatarCatalog.DEFAULT_ID).eye,
    material = "plush",
    clay = true,
    yaw = 0f,
    pitch = 0f,
    orbit = false,
    badge = false,
    depth = 6f,
    followPointer = false,
)

internal const val LaunchSplashSlotSec = 1.0f
internal const val LaunchSplashExitSec = 0.38f
internal const val LaunchSplashReducedExitSec = 0.20f
internal const val LaunchSplashAppReadyExitSec = 0.16f
/** 无论第几次启动，至少让首个 bot 播满 1 秒，避免热启动/已就绪时动画一闪而过。 */
internal const val LaunchSplashMinSec = 1.0f

internal val LaunchSplashSlotCount: Int get() = BotAvatarCatalog.items.size
internal val LaunchSplashRotationEndSec: Float get() = LaunchSplashSlotCount * LaunchSplashSlotSec
internal val LaunchSplashTotalSec: Float get() = LaunchSplashRotationEndSec + LaunchSplashExitSec
internal val LaunchSplashReducedTotalSec: Float get() = LaunchSplashRotationEndSec + LaunchSplashReducedExitSec

private val LaunchEaseOut = CubicBezierEasing(0.23f, 1f, 0.32f, 1f)

private fun launchEaseOut(x: Float): Float = LaunchEaseOut.transform(x.coerceIn(0f, 1f))

private fun launchSegment(t: Float, start: Float, end: Float): Float =
    ((t - start) / (end - start)).coerceIn(0f, 1f)

/** 每个 bot 槽位随机出来的动作脚本。 */
internal data class LaunchBotPlan(
    val avatarId: String,
    val name: String,
    val palette: BotPalette,
    val prefs: BotAvatarPrefs,
    val stateKey: String,
    val mood: AvatarMood,
    val yaw: Float,
    val pitch: Float,
)

// 只保留无状态粒子的节拍：idle 弹跳 / working 执行 / waiting 叹气 / alert 脉冲。
// thinking（三圆点）与 done（完成粒子绽放）会带出粒子观感，启动页不采用。
private val LaunchBotStates = listOf("idle", "working", "waiting", "alert")

/** 与 bot 形象模块的状态表情池对齐，避免随机出与身体节拍不搭的表情。 */
private val LaunchBotMoods: Map<String, List<AvatarMood>> = mapOf(
    "idle" to listOf(AvatarMood.HAPPY, AvatarMood.JOY, AvatarMood.NEUTRAL, AvatarMood.CURIOUS),
    "working" to listOf(AvatarMood.FOCUSED, AvatarMood.SMUG, AvatarMood.JOY, AvatarMood.NEUTRAL),
    "waiting" to listOf(AvatarMood.SHY, AvatarMood.CURIOUS, AvatarMood.NEUTRAL),
    "alert" to listOf(AvatarMood.SURPRISED, AvatarMood.FOCUSED),
)

/**
 * 给内置 bot 画廊逐个排槽位：第一只固定品牌默认 shape-sphere，其余按画廊顺序；
 * 动作状态打乱分配，表情从该状态的合法池里随机抽，3D 朝向随机。
 * 颜色固定取该 bot 的内置色板，不做随机；粒子与角标一律关闭。
 */
internal fun buildLaunchBotPlans(random: Random = Random.Default): List<LaunchBotPlan> {
    val states = LaunchBotStates.shuffled(random)
    // 第一只固定放品牌默认形象（shape-sphere），和 Android 12+ 系统启动图标同形，衔接更顺。
    val orderedItems = listOf(BotAvatarCatalog.default()) +
        BotAvatarCatalog.items.filterNot { it.id == BotAvatarCatalog.DEFAULT_ID }
    return orderedItems.mapIndexed { index, item ->
        val stateKey = states[index % states.size]
        val moods = LaunchBotMoods.getValue(stateKey)
        val mood = moods[random.nextInt(moods.size)]
        val yaw = random.nextFloat() * 0.30f - 0.15f
        val pitch = random.nextFloat() * 0.20f - 0.10f
        val palette = launchPaletteFor(item.id)
        LaunchBotPlan(
            avatarId = item.id,
            name = item.name,
            palette = palette,
            prefs = LaunchSplashAvatarPrefs.copy(
                avatarId = item.id,
                color = palette.base,
                eyeColor = palette.eye,
                material = "plush",
                clay = true,
                orbit = false,
                badge = false,
            ),
            stateKey = stateKey,
            mood = mood,
            yaw = yaw,
            pitch = pitch,
        )
    }
}

internal data class LaunchSplashFrame(
    val rootAlpha: Float,
    val avatarAlpha: Float,
    val avatarScale: Float,
    val avatarOffsetDp: Float,
    val wordAlpha: Float,
    val wordOffsetDp: Float,
    val finished: Boolean,
)

/**
 * 纯函数时间线，供 Compose 层与单测共用。
 * 轮换总长 = 内置 bot 数量 × 1s；正常动效追加 0.38s 退场，减弱动态效果追加 0.20s 退场。
 * 每个槽位内部的淡入 / 淡出由 [launchSlotFrame] 描述；App 提前就绪时的自动跳过由
 * [launchSkipExitProgress] 描述。
 */
internal fun launchSplashFrame(elapsedSec: Float, reducedMotion: Boolean): LaunchSplashFrame {
    val t = elapsedSec.coerceAtLeast(0f)
    val rotationEnd = LaunchSplashRotationEndSec
    val total = if (reducedMotion) LaunchSplashReducedTotalSec else LaunchSplashTotalSec
    if (reducedMotion) {
        val fadeIn = launchEaseOut(launchSegment(t, 0f, 0.18f))
        val fadeOut = launchEaseOut(launchSegment(t, rotationEnd, total))
        val word = launchEaseOut(launchSegment(t, 0.06f, 0.26f))
        return LaunchSplashFrame(
            rootAlpha = 1f - fadeOut,
            avatarAlpha = fadeIn,
            avatarScale = 1f,
            avatarOffsetDp = 0f,
            wordAlpha = word,
            wordOffsetDp = 0f,
            finished = t >= total,
        )
    }
    val enter = launchEaseOut(launchSegment(t, 0f, 0.42f))
    val word = launchEaseOut(launchSegment(t, 0.30f, 0.82f))
    val exit = launchEaseOut(launchSegment(t, rotationEnd, total))
    return LaunchSplashFrame(
        rootAlpha = 1f - exit,
        avatarAlpha = enter,
        avatarScale = 0.88f + 0.12f * enter + 0.04f * exit,
        avatarOffsetDp = (1f - enter) * 12f - exit * 8f,
        wordAlpha = word,
        wordOffsetDp = (1f - word) * 10f - exit * 6f,
        finished = t >= total,
    )
}

internal data class LaunchSlotFrame(val alpha: Float, val scale: Float)

/**
 * 单个 bot 槽位内的淡入淡出：前 220ms 淡入 + 0.92→1 缩放，最后 160ms 淡出 + 1.06 放大。
 * 最后一只不提前淡出，交给整屏退场；减弱动态效果时不做缩放。
 */
internal fun launchSlotFrame(elapsedSec: Float, slot: Int, reducedMotion: Boolean): LaunchSlotFrame {
    val lastSlot = LaunchSplashSlotCount - 1
    val local = (elapsedSec - slot * LaunchSplashSlotSec).coerceIn(0f, LaunchSplashSlotSec)
    val fadeIn = launchEaseOut(launchSegment(local, 0f, 0.22f))
    val fadeOut = if (slot < lastSlot) launchEaseOut(launchSegment(local, 0.84f, LaunchSplashSlotSec)) else 0f
    val alpha = fadeIn * (1f - fadeOut)
    val scale = if (reducedMotion) 1f else (0.92f + 0.08f * fadeIn) * (1f + 0.06f * fadeOut)
    return LaunchSlotFrame(alpha, scale)
}

/** App 提前就绪时的自动跳过退场进度（0→1，0.16s）。 */
internal fun launchSkipExitProgress(exitElapsedSec: Float): Float =
    launchEaseOut(launchSegment(exitElapsedSec, 0f, LaunchSplashAppReadyExitSec))

/** App 就绪后还要等多久才开始自动退场（保证至少展示 1 秒）。 */
internal fun launchReadyExitDelay(elapsedSec: Float): Float =
    (LaunchSplashMinSec - elapsedSec).coerceAtLeast(0f)

@Composable
private fun rememberReducedMotion(): Boolean =
    remember {
        runCatching { !android.animation.ValueAnimator.areAnimatorsEnabled() }.getOrDefault(false)
    }

@Composable
internal fun LaunchSplash(
    appReady: Boolean,
    onFinished: () -> Unit,
    modifier: Modifier = Modifier,
    reducedMotion: Boolean = rememberReducedMotion(),
) {
    val plans = remember { buildLaunchBotPlans() }
    val lastSlot = plans.lastIndex
    val totalSec = if (reducedMotion) LaunchSplashReducedTotalSec else LaunchSplashTotalSec
    val density = LocalDensity.current.density
    var elapsed by remember { mutableFloatStateOf(0f) }
    var slot by remember { mutableIntStateOf(0) }
    // -1 表示还在正常播放；>=0 表示 App 已就绪、正在自动跳过退场。
    var skipExitElapsed by remember { mutableFloatStateOf(-1f) }
    val currentOnFinished by rememberUpdatedState(onFinished)

    LaunchedEffect(reducedMotion, plans) {
        var last = withFrameNanos { it }
        var done = false
        while (!done) {
            withFrameNanos { now ->
                val dt = ((now - last) / 1_000_000_000f).coerceIn(0f, 0.05f)
                last = now
                if (skipExitElapsed >= 0f) {
                    skipExitElapsed += dt
                    if (skipExitElapsed >= LaunchSplashAppReadyExitSec) {
                        skipExitElapsed = LaunchSplashAppReadyExitSec
                        done = true
                    }
                } else {
                    elapsed = (elapsed + dt).coerceAtMost(totalSec)
                    val nextSlot = (elapsed / LaunchSplashSlotSec).toInt().coerceIn(0, lastSlot)
                    if (nextSlot != slot) slot = nextSlot
                    if (elapsed >= totalSec) done = true
                }
            }
        }
        currentOnFinished()
    }

    // App 在动画播完前就绪：立刻开始 0.16s 自动退场，不等待剩余槽位。
    // 如果已经进入自然退场段（7.0s 之后），就让它自然走完。
    // 至少展示 1 秒：热启动 / 已连接时也能看到首个 bot，不会一闪而过。
    LaunchedEffect(appReady) {
        if (!appReady) return@LaunchedEffect
        val waitMs = (launchReadyExitDelay(elapsed) * 1000f).toLong()
        if (waitMs > 0L) delay(waitMs)
        if (skipExitElapsed < 0f && elapsed < LaunchSplashRotationEndSec) {
            skipExitElapsed = 0f
        }
    }

    val splashBg = launchSplashBg(DshTheme.isLight)
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(splashBg)
            .graphicsLayer {
                val frame = launchSplashFrame(elapsed, reducedMotion)
                alpha = frame.rootAlpha * (1f - launchSkipExitProgress(skipExitElapsed))
            }
            // 启动画面期间吞掉所有触摸，避免用户点到下面已经开始加载的界面；没有手动跳过。
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        awaitPointerEvent().changes.forEach { it.consume() }
                    }
                }
            }
            .clearAndSetSemantics { contentDescription = "QuayBot 正在启动" },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .align(Alignment.Center)
                .offset(y = (-48).dp)
                .size(104.dp)
                .graphicsLayer {
                    val frame = launchSplashFrame(elapsed, reducedMotion)
                    val slotFrame = launchSlotFrame(elapsed, slot, reducedMotion)
                    val skip = launchSkipExitProgress(skipExitElapsed)
                    alpha = frame.avatarAlpha * slotFrame.alpha
                    val skipMotion = if (reducedMotion) 0f else skip
                    val scale = frame.avatarScale * slotFrame.scale + 0.04f * skipMotion
                    scaleX = scale
                    scaleY = scale
                    translationY = (frame.avatarOffsetDp - 8f * skipMotion) * density
                },
        ) {
            val plan = plans[slot.coerceIn(0, lastSlot)]
            BotAvatarView(
                prefs = plan.prefs,
                stateKey = plan.stateKey,
                lockedMood = plan.mood,
                viewYaw = plan.yaw,
                viewPitch = plan.pitch,
                animated = !reducedMotion,
                modifier = Modifier.fillMaxSize(),
            )
        }

        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 52.dp)
                .graphicsLayer {
                    val frame = launchSplashFrame(elapsed, reducedMotion)
                    val skip = launchSkipExitProgress(skipExitElapsed)
                    alpha = frame.wordAlpha
                    val skipMotion = if (reducedMotion) 0f else skip
                    translationY = (frame.wordOffsetDp - 6f * skipMotion) * density
                },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(5.dp)
                    .background(LaunchSplashAccent, CircleShape),
            )
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = "QuayBot",
                color = LaunchSplashInk,
                fontFamily = FontFamily.Serif,
                fontSize = 31.sp,
                fontWeight = FontWeight.Medium,
                letterSpacing = 0.2.sp,
            )
        }
    }
}
