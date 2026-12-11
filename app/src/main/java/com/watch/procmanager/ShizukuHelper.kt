package com.watch.procmanager

import android.content.pm.PackageManager
import rikka.shizuku.Shizuku

/**
 * Shizuku / Whizuku 状态封装。
 *
 * 兼容说明：官方 Shizuku、Whizuku 及各社区分支均实现了同一套 Shizuku API/Binder 协议，
 * 本应用通过官方 API（dev.rikka.shizuku）对接，服务端无论用哪种方式激活（无线调试、
 * 电脑 adb、Root、Dhizuku 等）都无需本应用做任何改动。
 *
 * 授权流程：
 * 1. 服务端（Shizuku/Whizuku）运行后，通过 ContentProvider 机制把 Binder 交给本应用
 * 2. 本应用调用 Shizuku.requestPermission()，由服务端弹出授权对话框
 * 3. 授权结果通过 OnRequestPermissionResultListener 回调
 */
object ShizukuHelper {

    const val REQUEST_CODE = 10086

    /** Shizuku/Whizuku 服务是否在运行（Binder 是否存活） */
    fun isBinderAlive(): Boolean = try {
        Shizuku.pingBinder() && !Shizuku.isPreV11()
    } catch (e: Exception) {
        false
    }

    /** 当前应用是否已获得授权 */
    fun isGranted(): Boolean = try {
        isBinderAlive() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (e: Exception) {
        false
    }

    /**
     * 用户是否曾选择"拒绝且不再询问"。
     * 为 true 时再调 requestPermission() 不会弹窗，需引导用户去 Shizuku/Whizuku 应用里手动允许。
     */
    fun shouldShowRationale(): Boolean = try {
        isBinderAlive() && Shizuku.shouldShowRequestPermissionRationale()
    } catch (e: Exception) {
        false
    }

    /** 弹出服务端（Shizuku/Whizuku）的授权对话框 */
    fun requestPermission() {
        try {
            if (isBinderAlive() && !Shizuku.isPreV11()) {
                Shizuku.requestPermission(REQUEST_CODE)
            }
        } catch (e: Exception) {
            // 忽略：Binder 刚好死亡等情况
        }
    }

    /** 当前服务端以什么身份运行：0 = root，2000 = ADB shell */
    fun uid(): Int = try {
        Shizuku.getUid()
    } catch (e: Exception) {
        -1
    }
}
