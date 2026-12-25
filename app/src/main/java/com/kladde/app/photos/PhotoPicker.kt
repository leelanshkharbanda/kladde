package com.kladde.app.photos

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore

internal object PhotoPicker {
    fun intent(): Intent =
        Intent(MediaStore.ACTION_PICK_IMAGES)
            .setType("image/*")
            .putExtra(MediaStore.EXTRA_PICK_IMAGES_MAX, MAX_SELECTED_PHOTOS)
            .putExtra(MediaStore.EXTRA_PICK_IMAGES_IN_ORDER, true)

    fun selected(
        resultCode: Int,
        data: Intent?,
    ): List<Uri> {
        if (resultCode != Activity.RESULT_OK || data == null) return emptyList()
        val clip = data.clipData ?: return listOfNotNull(data.data)
        if (clip.itemCount !in 1..MAX_SELECTED_PHOTOS) return emptyList()
        return (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri }.distinct()
    }
}
