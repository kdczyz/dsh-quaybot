package com.dsh.remote.ui.screens.feedback

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.dsh.remote.feedback.FeedbackHaptics
import com.dsh.remote.feedback.LocalFeedbackRuntime
import com.dsh.remote.feedback.ShakeDetector
import com.dsh.remote.ui.screens.chat.BotScreenPipController
import com.dsh.remote.ui.screens.chat.HostScreenPipController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 全局摇一摇反馈宿主：挂在 Activity 根布局上，前台任意页面摇动手机都会从底部弹出反馈抽屉。
 *
 * - 只在前台（RESUMED）注册加速度计，切后台/熄屏立即注销，不常驻耗电；
 * - 画中画悬浮窗状态不触发；
 * - 抽屉展开时触发短促震动反馈；
 * - 发送走本机反馈服务器（127.0.0.1 随机端口），成功后关闭抽屉。
 */
@Composable
fun ShakeFeedbackHost() {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var visible by remember { mutableStateOf(false) }
    val detector = remember { ShakeDetector() }
    val sensorManager = remember(context) {
        context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    }
    val accelerometer = remember(sensorManager) {
        sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    }

    DisposableEffect(lifecycleOwner, sensorManager, accelerometer) {
        if (sensorManager == null || accelerometer == null) {
            onDispose { }
        } else {
            val listener = object : SensorEventListener {
                override fun onSensorChanged(event: SensorEvent?) {
                    if (event == null || event.sensor.type != Sensor.TYPE_ACCELEROMETER) return
                    if (visible) return
                    if (HostScreenPipController.isInPip || BotScreenPipController.isInPip) return
                    val values = event.values
                    if (values == null || values.size < 3) return
                    val triggered = detector.onSample(
                        x = values[0],
                        y = values[1],
                        z = values[2],
                        timestampMs = event.timestamp / 1_000_000L,
                    )
                    if (!triggered) return
                    detector.reset()
                    FeedbackHaptics.vibrateShakeOpen(context)
                    visible = true
                }

                override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
            }

            fun register() {
                detector.reset()
                // 抽屉打开期间也保持监听，onSensorChanged 里用 visible 短路；
                // 这样抽屉关闭后无需等待下一次前后台切换即可继续响应摇一摇。
                val registered = runCatching {
                    sensorManager.registerListener(
                        listener,
                        accelerometer,
                        SensorManager.SENSOR_DELAY_GAME,
                    )
                }.getOrDefault(false)
                if (!registered) {
                    // 个别机型对 GAME 采样率注册失败时回退到 UI 采样率。
                    runCatching {
                        sensorManager.registerListener(
                            listener,
                            accelerometer,
                            SensorManager.SENSOR_DELAY_UI,
                        )
                    }
                }
            }

            val observer = LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_RESUME -> register()
                    Lifecycle.Event.ON_PAUSE -> runCatching {
                        sensorManager.unregisterListener(listener)
                    }
                    else -> Unit
                }
            }
            lifecycleOwner.lifecycle.addObserver(observer)
            if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                register()
            }
            onDispose {
                lifecycleOwner.lifecycle.removeObserver(observer)
                runCatching { sensorManager.unregisterListener(listener) }
            }
        }
    }

    if (visible) {
        ShakeFeedbackSheet(
            onSubmit = { category, text, contact ->
                withContext(Dispatchers.IO) {
                    LocalFeedbackRuntime.submit(
                        context = context,
                        category = category,
                        text = text,
                        contact = contact,
                    )
                }.map { Unit }
            },
            onClose = {
                visible = false
                detector.reset()
            },
        )
    }
}
