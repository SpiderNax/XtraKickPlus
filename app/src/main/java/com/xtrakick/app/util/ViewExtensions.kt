package com.xtrakick.app.util

import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.google.android.material.appbar.AppBarLayout

fun AppBarLayout.observeLift(recyclerView: RecyclerView): () -> Unit {
    setLiftOnScrollTargetView(recyclerView)
    val scrollListener = object : RecyclerView.OnScrollListener() {
        override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
            isLifted = recyclerView.canScrollVertically(-1)
        }
    }
    val layoutListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
        isLifted = recyclerView.canScrollVertically(-1)
    }
    recyclerView.addOnScrollListener(scrollListener)
    recyclerView.addOnLayoutChangeListener(layoutListener)
    isLifted = recyclerView.canScrollVertically(-1)
    return {
        recyclerView.removeOnScrollListener(scrollListener)
        recyclerView.removeOnLayoutChangeListener(layoutListener)
    }
}

val View.isKeyboardShown: Boolean
    get() {
        val rect = Rect()
        getWindowVisibleDisplayFrame(rect)
        val screenHeight = rootView.height

        // rect.bottom is the position above soft keypad or device button.
        // if keypad is shown, the r.bottom is smaller than that before.
        val keypadHeight = screenHeight - rect.bottom
        return keypadHeight > screenHeight * 0.15
    }

fun ViewPager2.reduceDragSensitivity() {
    try {
        val recyclerViewField = ViewPager2::class.java.getDeclaredField("mRecyclerView")
        recyclerViewField.isAccessible = true
        val recyclerView = recyclerViewField.get(this) as RecyclerView

        val touchSlopField = RecyclerView::class.java.getDeclaredField("mTouchSlop")
        touchSlopField.isAccessible = true
        val touchSlop = touchSlopField.get(recyclerView) as Int
        touchSlopField.set(recyclerView, touchSlop * 2)
    } catch (e: Exception) {
    }
}

fun applyTvCardFocusBehavior(card: ViewGroup) {
    if (!card.context.isTvDevice()) return
    card.isFocusable = true
    card.isClickable = true
    card.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
    val liftPx = 8f * card.resources.displayMetrics.density
    card.setOnFocusChangeListener { v, hasFocus ->
        v.animate()
            .scaleX(if (hasFocus) 1.03f else 1.0f)
            .scaleY(if (hasFocus) 1.03f else 1.0f)
            .translationZ(if (hasFocus) liftPx else 0f)
            .setDuration(120L)
            .start()
    }
}
