package com.dsh.remote.ui.screens

import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import androidx.activity.result.contract.ActivityResultContract

/**
 * 拍照契约：除写入 [MediaStore.EXTRA_OUTPUT] 外，同时把输出 Uri 挂到 ClipData 并授予读写权限。
 *
 * 系统相机是独立进程，只带 EXTRA_OUTPUT 时部分厂商相机拿不到 FileProvider 授权，
 * 表现为拍照页返回失败或直接闪退；显式授权可避免这一层失败。
 */
internal class CameraTakePictureContract : ActivityResultContract<Uri, Boolean>() {
    override fun createIntent(context: Context, input: Uri): Intent =
        Intent(MediaStore.ACTION_IMAGE_CAPTURE)
            .apply {
                putExtra(MediaStore.EXTRA_OUTPUT, input)
                clipData = ClipData.newRawUri("camera-output", input)
                addFlags(
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            }

    override fun parseResult(resultCode: Int, intent: Intent?): Boolean =
        resultCode == Activity.RESULT_OK
}
