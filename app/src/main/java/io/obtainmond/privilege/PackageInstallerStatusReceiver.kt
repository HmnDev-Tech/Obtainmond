package io.obtainmond.privilege

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import io.obtainmond.R

class PackageInstallerStatusReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent == null) return
        val status = intent.getIntExtra(
            PackageInstaller.EXTRA_STATUS,
            PackageInstaller.STATUS_FAILURE
        )
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            val confirmIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(Intent.EXTRA_INTENT)
            }
            val started = confirmIntent?.let { confirmation ->
                confirmation.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { context.startActivity(confirmation) }.isSuccess
            } ?: false
            if (!started) {
                val failure = Intent(intent)
                    .putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
                    .putExtra(
                        PackageInstaller.EXTRA_STATUS_MESSAGE,
                        context.getString(R.string.package_install_confirmation_unavailable)
                    )
                PrivilegeManager.onPackageInstallerResult(failure)
            }
        } else if (status >= PackageInstaller.STATUS_SUCCESS) {
            PrivilegeManager.onPackageInstallerResult(intent)
        }
    }
}
