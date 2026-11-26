package tl.kinos.employeeattendance

import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.widget.doAfterTextChanged
import kotlin.concurrent.thread

internal class ServerSettings(
    private val activity: MainActivity,
    private val current: TrustedOrigin?,
    private val canSwitch: Boolean,
    private val save: (TrustedOrigin, Boolean) -> Boolean,
) {
    private val content = activity.layoutInflater.inflate(R.layout.server_settings, null)
    private val address = content.findViewById<EditText>(R.id.serverAddress)
    private val status = content.findViewById<TextView>(R.id.serverTestStatus)
    private val test = content.findViewById<Button>(R.id.testServer)
    private val restore = content.findViewById<Button>(R.id.restoreServer)
    private val dialog = AlertDialog.Builder(activity)
        .setTitle(R.string.server_settings)
        .setView(content)
        .setNegativeButton(android.R.string.cancel, null)
        .setPositiveButton(R.string.save_server, null)
        .create()
    private val defaultOrigin = TrustedOrigin.httpsOrigin(BackendConfig.defaultBaseUrl())
    private var testing: Thread? = null
    private var confirmation: AlertDialog? = null
    private var tested: TrustedOrigin? = null
    private var restoring = false

    fun show() {
        val effective = current?.baseUrl ?: activity.getString(R.string.invalid_server)
        content.findViewById<TextView>(R.id.currentServer).text =
            activity.getString(R.string.current_server, effective)
        address.setText(current?.baseUrl.orEmpty())
        dialog.setOnDismissListener {
            testing?.interrupt()
            testing = null
            confirmation?.dismiss()
            confirmation = null
        }
        dialog.show()
        val saveButton = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        saveButton.isEnabled = false
        test.isEnabled = canSwitch
        restore.isEnabled = defaultOrigin != null && (canSwitch || defaultOrigin == current)
        if (!canSwitch) status.setText(R.string.webview_profile_unavailable)

        address.doAfterTextChanged {
            testing?.interrupt()
            testing = null
            tested = null
            restoring = false
            test.isEnabled = canSwitch
            saveButton.isEnabled = false
            if (canSwitch) status.text = ""
            address.error = null
        }
        test.setOnClickListener {
            val candidate = TrustedOrigin.httpsOrigin(address.text.toString())
            if (candidate == null) {
                status.text = ""
                address.error = activity.getString(R.string.invalid_server)
            } else {
                probe(candidate)
            }
        }
        restore.setOnClickListener {
            val candidate = defaultOrigin ?: return@setOnClickListener
            address.setText(candidate.baseUrl)
            restoring = true
            if (candidate == current) {
                if (BackendConfig.hasOverride(activity)) {
                    tested = candidate
                    status.setText(R.string.server_restore_ready)
                    saveButton.isEnabled = true
                } else {
                    status.setText(R.string.server_already_default)
                }
            } else {
                probe(candidate)
            }
        }
        saveButton.setOnClickListener {
            val candidate = tested ?: return@setOnClickListener
            val restoreDefault = restoring
            if (candidate == current && !restoreDefault) return@setOnClickListener
            confirmation = AlertDialog.Builder(activity)
                .setTitle(if (restoreDefault) R.string.restore_server else R.string.switch_server)
                .setMessage(activity.getString(
                    if (candidate == current) R.string.confirm_restore else R.string.confirm_switch,
                    candidate.baseUrl,
                ))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.confirm_server) { _, _ ->
                    if (save(candidate, restoreDefault)) dialog.dismiss()
                    else status.setText(R.string.server_save_failed)
                }
                .show()
        }
    }

    fun dismiss() = dialog.dismiss()

    private fun probe(candidate: TrustedOrigin) {
        val saveButton = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        testing?.interrupt()
        tested = null
        test.isEnabled = false
        saveButton.isEnabled = false
        status.setText(R.string.testing_server)
        testing = thread(start = false, isDaemon = true, name = "Attendance server test") {
            val worker = Thread.currentThread()
            val result = ServerProbe.test(candidate)
            activity.runOnUiThread {
                if (!dialog.isShowing || testing !== worker) return@runOnUiThread
                testing = null
                test.isEnabled = canSwitch
                status.setText(when (result) {
                    ServerProbe.Result.COMPATIBLE -> R.string.server_test_ok
                    ServerProbe.Result.CONNECTION_FAILED -> R.string.error_connection_failed
                    ServerProbe.Result.TLS_FAILED -> R.string.error_tls
                    ServerProbe.Result.UNEXPECTED_RESPONSE -> R.string.server_unexpected
                })
                if (result == ServerProbe.Result.COMPATIBLE) {
                    tested = candidate
                    saveButton.isEnabled = restoring || candidate != current
                }
            }
        }.also(Thread::start)
    }
}
