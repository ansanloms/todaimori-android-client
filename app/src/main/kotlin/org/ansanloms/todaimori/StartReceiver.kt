package org.ansanloms.todaimori

import android.app.ForegroundServiceStartNotAllowedException
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

// 端末の起動、app の更新、A2DP の接続で service を始める。切断では何もしない。
class StartReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> {}
            BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED ->
                if (intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1) != BluetoothProfile.STATE_CONNECTED) return
            else -> return
        }
        if (!Settings.enabled(context)) return
        try {
            context.startForegroundService(Intent(context, GuideService::class.java))
        } catch (e: ForegroundServiceStartNotAllowedException) {
            // 電池の最適化から外していないと、背景からは始められない。
            Log.w("todaimori", "背景から始められない", e)
            GuideService.startRefused = true
            GuideService.listener?.invoke()
        }
    }
}
