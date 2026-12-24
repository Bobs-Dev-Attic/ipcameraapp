package com.bobsdevattic.ipcamera

import android.content.Context
import androidx.annotation.DrawableRes

/** How the Cameras page shows its cameras. [minWidth] in dp decides how many fit side by side. */
enum class CameraLayout(val label: String, @param:DrawableRes val icon: Int, val minWidth: Int, val footer: Boolean) {
    LARGE("Large", R.drawable.ic_view_agenda, 300, true),
    GRID("Grid", R.drawable.ic_grid_view, 150, true),
    LARGE_VIDEO("Large, video only", R.drawable.ic_crop_16_9, 300, false),
    GRID_VIDEO("Grid, video only", R.drawable.ic_apps, 150, false);

    val next: CameraLayout get() = entries[(ordinal + 1) % entries.size]

    companion object {
        private const val KEY = "layout"

        private fun prefs(context: Context) = context.getSharedPreferences("display", Context.MODE_PRIVATE)

        fun load(context: Context): CameraLayout {
            val name = prefs(context).getString(KEY, null)
            return entries.find { it.name == name } ?: LARGE
        }

        fun save(context: Context, layout: CameraLayout) {
            prefs(context).edit().putString(KEY, layout.name).apply()
        }
    }
}
