package com.mingdai.toTool.system

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent

/**
 * 只读取当前前台应用的包名，供「全局方向调节」套用分应用规则。
 * 不读取窗口内容，也不保存任何页面文字。
 */
class OrientationAccessibilityService : AccessibilityService() {
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val packageName = event.packageName?.toString()?.takeIf { it.isNotBlank() } ?: return
        OrientationOverlayController.applyForeground(this, packageName)
    }

    override fun onInterrupt() = Unit
}
