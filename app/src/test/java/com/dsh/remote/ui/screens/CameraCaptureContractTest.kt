package com.dsh.remote.ui.screens

import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@ConscryptMode(ConscryptMode.Mode.OFF)
class CameraCaptureContractTest {

    @Test
    fun cameraIntentCarriesOutputUriAndReadWriteGrant() {
        val uri = Uri.parse("content://com.dsh.remote.fileprovider/camera/shot_1.jpg")
        val intent = CameraTakePictureContract().createIntent(
            RuntimeEnvironment.getApplication(),
            uri,
        )

        assertEquals(MediaStore.ACTION_IMAGE_CAPTURE, intent.action)
        assertEquals(uri, intent.getParcelableExtra<Uri>(MediaStore.EXTRA_OUTPUT))
        val clip = intent.clipData
        assertNotNull(clip)
        assertEquals(uri, clip?.getItemAt(0)?.uri)
        assertTrue(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertTrue(intent.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION != 0)
    }
}
