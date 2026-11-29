package net.activitywatch.android

import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.ViewGroup
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

internal fun isSystemNightMode(config: Configuration): Boolean =
    config.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES

internal fun AppCompatActivity.isSystemNightMode(): Boolean =
    isSystemNightMode(resources.configuration)

private fun AppCompatActivity.applySystemBarAppearance(darkContent: Boolean) {
    if (darkContent) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
    } else {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.BLACK),
            navigationBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.BLACK),
        )
    }
    val color = ContextCompat.getColor(this, R.color.page_canvas)
    window.setBackgroundDrawable(ColorDrawable(color))
    findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
        ?.setBackgroundResource(R.drawable.page_background)
}

/** Call after setting the content view, so the activity root owns the safe areas. */
internal fun AppCompatActivity.applySafeWindowInsets() {
    applySystemBarAppearance(darkContent = isSystemNightMode())
    val root = findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
    val left = root.paddingLeft
    val top = root.paddingTop
    val right = root.paddingRight
    val bottom = root.paddingBottom
    ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
        val safe = insets.getInsets(
            WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
                or WindowInsetsCompat.Type.ime()
        )
        view.setPadding(left + safe.left, top + safe.top, right + safe.right, bottom + safe.bottom)
        WindowInsetsCompat.CONSUMED
    }
    ViewCompat.requestApplyInsets(root)
}
