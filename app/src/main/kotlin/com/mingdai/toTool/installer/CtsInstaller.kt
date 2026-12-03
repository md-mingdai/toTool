package com.mingdai.toTool.installer

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import java.io.File

/**
 * OPPO / realme / OnePlus 等 ColorOS 系设备上，系统安装器可能被换成厂商工作流，
 * 需要安装 CTS 权限兼容应用（CtsPermissionApp）才能恢复原生安装。
 * 该 APK 随应用打包在 assets/cts 下，这里负责导出并交给系统安装。
 */
object CtsInstaller {
    const val PACKAGE = "com.android.cts.permissionapp"
    const val ACTION_INSTALL_RESULT = "com.mingdai.toTool.CTS_INSTALL_RESULT"
    private const val ASSET = "cts/CtsPermissionApp.apk"

    fun isInstalled(context: Context): Boolean =
        runCatching { context.packageManager.getPackageInfo(PACKAGE, 0) }.isSuccess

    /** 是否是需要 CTS 兼容应用的厂商（ColorOS 系）。 */
    fun needsCtsApp(): Boolean {
        val brand = (Build.BRAND + " " + Build.MANUFACTURER).lowercase()
        return listOf("oppo", "realme", "oneplus", "oplus").any { it in brand }
    }

    /** 是否应该向用户提示安装 CTS 应用。 */
    fun shouldPrompt(context: Context): Boolean = needsCtsApp() && !isInstalled(context)

    /**
     * 通过 PackageInstaller 会话安装内置 APK。返回 sessionId；结果通过
     * [ACTION_INSTALL_RESULT] 广播获得。失败抛出异常。
     */
    fun install(context: Context): Int {
        val dir = File(context.cacheDir, "cts").apply { mkdirs() }
        val file = File(dir, "CtsPermissionApp.apk")
        context.assets.open(ASSET).use { input ->
            file.outputStream().use { output -> input.copyTo(output) }
        }
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setSize(file.length())
        val sessionId = installer.createSession(params)
        var committed = false
        try {
            installer.openSession(sessionId).use { session ->
                file.inputStream().use { input ->
                    session.openWrite("CtsPermissionApp.apk", 0, file.length()).use { output ->
                        input.copyTo(output)
                        session.fsync(output)
                    }
                }
                val intent = Intent(ACTION_INSTALL_RESULT).setPackage(context.packageName)
                val pending = PendingIntent.getBroadcast(
                    context,
                    sessionId,
                    intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
                )
                session.commit(pending.intentSender)
                committed = true
            }
        } finally {
            if (!committed) runCatching { installer.abandonSession(sessionId) }
        }
        return sessionId
    }
}
