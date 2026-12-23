package com.kladde.app.photos

import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PhotoPickerContractTest {
    @Test
    fun constructsOnlyAnOrderedImagePickerWithTheIntakeCap() {
        val intent = PhotoPicker.intent()
        assertEquals(MediaStore.ACTION_PICK_IMAGES, intent.action)
        assertEquals("image/*", intent.type)
        assertEquals(MAX_SELECTED_PHOTOS, intent.getIntExtra(MediaStore.EXTRA_PICK_IMAGES_MAX, 0))
        assertTrue(intent.getBooleanExtra(MediaStore.EXTRA_PICK_IMAGES_IN_ORDER, false))
        assertEquals(0, intent.flags)
        assertNull(intent.data)
        assertNull(intent.clipData)
    }

    @Test
    fun fakeResultUrisAreOnlyReadInOrderWithinTheSameCapAndNeverOnCancel() {
        val first = Uri.parse("content://fixture/first")
        val second = Uri.parse("content://fixture/second")
        val synthetic =
            ClipData.newRawUri("Synthetic selection", second).apply {
                addItem(ClipData.Item(first))
                addItem(ClipData.Item(second))
            }
        val result = Intent().apply { clipData = synthetic }
        assertEquals(listOf(second, first), PhotoPicker.selected(Activity.RESULT_OK, result))
        assertTrue(PhotoPicker.selected(Activity.RESULT_CANCELED, result).isEmpty())
        assertEquals(listOf(first), PhotoPicker.selected(Activity.RESULT_OK, Intent().setData(first)))
        repeat(MAX_SELECTED_PHOTOS) { synthetic.addItem(ClipData.Item(first)) }
        assertTrue(PhotoPicker.selected(Activity.RESULT_OK, result).isEmpty())
    }
}
