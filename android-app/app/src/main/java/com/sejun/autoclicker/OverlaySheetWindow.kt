package com.sejun.autoclicker

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ScrollView

/**
 * [Activity] 없이 서비스([AutoClickService])에서 하단 시트([SheetDialog], [InputSheet], [RoomSheet], [MenuSheet])를
 * 화면 위에 바로 띄우기 위한 오버레이 창 틀.
 */
internal class OverlaySheetWindow(
    private val context: Context,
    private val content: View,
    private val cancelable: Boolean = true,
    private val focusable: Boolean = false,
) {
    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var backdrop: FrameLayout? = null
    var onDismiss: (() -> Unit)? = null

    fun show() {
        dismiss()
        val container = object : FrameLayout(context) {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                if (cancelable && event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
                    dismiss()
                    return true
                }
                return super.dispatchKeyEvent(event)
            }
        }.apply {
            setBackgroundColor(Color.parseColor("#88000000"))
            isFocusableInTouchMode = this@OverlaySheetWindow.focusable
            if (cancelable) {
                setOnClickListener { dismiss() }
            }
        }

        // 내용이 화면보다 길면 스크롤될 수 있게 감싼다
        val scroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            isFillViewport = false
            isClickable = true
            addView(content, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ))
        }
        val maxH = (context.resources.displayMetrics.heightPixels * 0.85f).toInt()
        val sheetLp = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM
        )
        // 최대 높이 제한을 위해 래퍼에 post로 maxHeight를 맞추기보다 ScrollView를 직접 제한
        container.addView(scroll, sheetLp)
        scroll.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            if (v.height > maxH) {
                v.layoutParams = (v.layoutParams as FrameLayout.LayoutParams).apply { height = maxH }
            }
        }

        val flags = (if (focusable) 0 else WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            flags,
            PixelFormat.TRANSLUCENT
        ).apply {
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        }

        wm.addView(container, lp)
        backdrop = container
        if (focusable) container.requestFocus()
    }

    fun dismiss() {
        val v = backdrop ?: return
        backdrop = null
        try { wm.removeView(v) } catch (_: Exception) { }
        onDismiss?.invoke()
    }
}
