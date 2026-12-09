package com.andrerinas.openheadunit.main

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.fragment.findNavController
import com.andrerinas.openheadunit.App
import com.andrerinas.openheadunit.R
import com.andrerinas.openheadunit.aap.AapProjectionActivity
import com.andrerinas.openheadunit.aap.AapService
import com.andrerinas.openheadunit.aap.WirelessScopePolicy
import com.andrerinas.openheadunit.connection.CommManager
import com.andrerinas.openheadunit.hud.DashboardMap
import com.andrerinas.openheadunit.utils.BluetoothHelper
import com.andrerinas.openheadunit.utils.Settings
import com.andrerinas.openheadunit.utils.WirelessPreflight
import com.andrerinas.openheadunit.utils.AutoConnectOnStart
import com.andrerinas.openheadunit.utils.AppLog
import com.andrerinas.openheadunit.utils.WirelessStatus
import com.andrerinas.openheadunit.utils.WirelessStatusText
import android.widget.LinearLayout
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch

/** The car's standby screen. Wireless pairing is the primary path; USB remains a fallback. */
class HomeFragment : Fragment() {
    private val app get() = App.provide(requireContext())
    private var activeDialog: androidx.appcompat.app.AlertDialog? = null
    private val bluetoothPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) selectPhone()
        else showBluetoothHelp(R.string.bt_permission_denied)
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, state: Bundle?): View =
        inflater.inflate(R.layout.fragment_home, container, false)

    override fun onViewCreated(view: View, state: Bundle?) {
        view.findViewById<View>(R.id.wifi_button).setOnClickListener {
            if (!app.commManager.isConnected) {
                // Say up front what will stop wireless, instead of letting it fail in the log.
                WirelessPreflight.run(requireContext()).firstOrNull()?.let {
                    android.widget.Toast.makeText(requireContext(), WirelessStatusText.of(it), android.widget.Toast.LENGTH_LONG).show()
                }
            }
            if (app.commManager.isConnected) openProjection()
            else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
                bluetoothPermission.launch(Manifest.permission.BLUETOOTH_CONNECT)
            } else selectPhone()
        }
        view.findViewById<View>(R.id.usb_button).setOnClickListener {
            if (app.commManager.isConnected) openProjection()
            else findNavController().navigate(R.id.action_homeFragment_to_usbListFragment)
        }
        view.findViewById<View>(R.id.settings_button).setOnClickListener {
            startActivity(Intent(requireContext(), SettingsActivity::class.java))
        }
        // Going back to the car does not tear down a connection or disable reconnect.
        view.findViewById<View>(R.id.exit_button).setOnClickListener { requireActivity().moveTaskToBack(true) }
        bindAutoConnectSwitch(view)
        bindDashboardMapSwitch(view)
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                app.commManager.connectionState.collect { state ->
                    // A session starting or ending changes what the map switch's line says.
                    refreshDashboardMapLine?.invoke()
                    val status = when (state) {
                        is CommManager.ConnectionState.Disconnected -> R.string.da_ready
                        is CommManager.ConnectionState.TransportStarted -> R.string.da_connected
                        else -> R.string.da_connecting
                    }
                    view.findViewById<TextView>(R.id.connection_status).setText(status)
                    view.findViewById<MaterialButton>(R.id.wifi_button).setText(
                        if (app.commManager.isConnected) R.string.da_open else R.string.da_connect)
                }
            }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { WirelessStatus.state.collect { renderChecklist(view, it) } }
                launch { com.andrerinas.openheadunit.utils.update.UpdateChecker.state.collect { renderUpdate(view, it) } }
                // Cheap reads (permissions, switches); every few seconds so a fixed problem clears
                // without leaving the screen.
                while (isActive) {
                    WirelessPreflight.run(requireContext())
                    delay(3000)
                }
            }
        }
        maybeConnectAutomatically()
        // At most twice a day and only online; a newer BLYD then shows as a pill in the header.
        com.andrerinas.openheadunit.utils.update.UpdateChecker.checkIfDue(requireContext())
        view.findViewById<View>(R.id.update_button).setOnClickListener {
            startActivity(Intent(requireContext(), SettingsActivity::class.java)
                .putExtra(SettingsActivity.EXTRA_DESTINATION, R.id.aboutFragment))
        }
        if (app.settings.autoStartOnBoot || app.settings.autoStartOnScreenOn) {
            ContextCompat.startForegroundService(requireContext(), Intent(requireContext(), AapService::class.java))
        }
    }

    /**
     * The home screen's "Connect automatically" switch: the same choice as in Connection setup.
     * Turning it on while nothing is connected also connects now, as if BLYD had just opened.
     */
    private fun bindAutoConnectSwitch(root: View) {
        val switch = root.findViewById<com.google.android.material.materialswitch.MaterialSwitch>(R.id.autoconnect_switch)
        val state = root.findViewById<TextView>(R.id.autoconnect_state)
        fun show(on: Boolean) {
            switch.setOnCheckedChangeListener(null)
            switch.isChecked = on
            state.setText(if (on) R.string.autoconnect_on else R.string.autoconnect_off)
            switch.setOnCheckedChangeListener { _, checked ->
                AutoConnectOnStart.setEnabled(requireContext(), checked)
                state.setText(if (checked) R.string.autoconnect_on else R.string.autoconnect_off)
                AppLog.i("AutoConnect: switched ${if (checked) "on" else "off"} on the home screen")
                if (checked) maybeConnectAutomatically(now = true)
            }
        }
        show(AutoConnectOnStart.isEnabled(requireContext()))
        root.findViewById<View>(R.id.autoconnect_row).setOnClickListener { switch.toggle() }
        // Connection setup can change it too; read it again whenever the home screen comes back.
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                val on = AutoConnectOnStart.isEnabled(requireContext())
                if (switch.isChecked != on) show(on)
            }
        }
    }

    private var refreshDashboardMapLine: (() -> Unit)? = null

    // The advice about the car's own Wi-Fi sits under the checklist, which is below the fold on a
    // 720 dp tall screen (the Sealion 06's is one): nobody would see it. The first time it shows
    // on this screen it is brought into view. Problems are left where they always were.
    private var adviceBroughtIntoView = false

    /**
     * The home screen's "Map behind the wheel" switch: the same choice as in Settings, and the
     * same on every connection, USB or wireless (hud/DashboardMap). It acts at once where the
     * session that is up allows it and says so where it cannot. Hidden where the car has no
     * dashboard display.
     */
    private fun bindDashboardMapSwitch(root: View) {
        val row = root.findViewById<View>(R.id.dashboard_map_row)
        val available = runCatching { DashboardMap.available(requireContext()) }.getOrDefault(false)
        row.visibility = if (available) View.VISIBLE else View.GONE
        if (!available) return
        val switch = root.findViewById<com.google.android.material.materialswitch.MaterialSwitch>(R.id.dashboard_map_switch)
        val line = root.findViewById<TextView>(R.id.dashboard_map_state)
        fun say(state: DashboardMap.State) = line.setText(when (state) {
            DashboardMap.State.OFF -> R.string.dashboard_map_off
            DashboardMap.State.ON -> R.string.dashboard_map_on
            DashboardMap.State.ON_FROM_NEXT_CONNECTION -> R.string.dashboard_map_next
        })
        fun show() {
            val on = app.settings.clusterMapEnabled
            switch.setOnCheckedChangeListener(null)
            switch.isChecked = on
            say(DashboardMap.state(on, app.commManager.dashboardAnnounced))
            switch.setOnCheckedChangeListener { _, checked ->
                app.settings.clusterMapEnabled = checked
                val now = DashboardMap.onSwitched(requireContext(), checked, app.commManager.dashboardAnnounced)
                say(now)
                AppLog.i("DashboardMap: turned ${if (checked) "on" else "off"} from the home screen ($now)")
                if (now == DashboardMap.State.ON_FROM_NEXT_CONNECTION) {
                    android.widget.Toast.makeText(requireContext(), R.string.dashboard_map_reconnect, android.widget.Toast.LENGTH_LONG).show()
                }
                if (checked) explainDashboardMapOnce()
            }
        }
        show()
        row.setOnClickListener { switch.toggle() }
        refreshDashboardMapLine = { if (view != null) say(DashboardMap.state(switch.isChecked, app.commManager.dashboardAnnounced)) }
        // Settings can change it too; read it again whenever the home screen comes back.
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) { show() }
        }
    }

    /** What the driver has to do on the car's side, said once: the first time the map is turned on. */
    private fun explainDashboardMapOnce() {
        if (app.settings.dashboardMapExplained) return
        app.settings.dashboardMapExplained = true
        activeDialog?.dismiss()
        activeDialog = MaterialAlertDialogBuilder(requireContext(), R.style.DarkAlertDialog)
            .setTitle(R.string.dashboard_map_title)
            .setMessage(R.string.dashboard_map_help)
            .setPositiveButton(android.R.string.ok, null)
            .setNeutralButton(R.string.dashboard_map_options) { _, _ ->
                startActivity(Intent(requireContext(), SettingsActivity::class.java)
                    .putExtra(SettingsActivity.EXTRA_DESTINATION, R.id.dashboardMapFragment))
            }
            .show()
    }

    /**
     * Once per app start, press Connect phone for the last phone, so starting the car (which
     * launches BLYD) brings Android Auto up by itself. See AutoConnectOnStart. [now] is the home
     * switch being turned on: it connects at once, even if this app start already did.
     */
    private fun maybeConnectAutomatically(now: Boolean = false) {
        val ctx = requireContext()
        val settings = app.settings
        val phone = AutoConnectOnStart.lastPhone(ctx, settings.autoStartBluetoothDeviceMacs)
        val go = AutoConnectOnStart.shouldConnect(
            enabled = AutoConnectOnStart.isEnabled(ctx),
            alreadyDone = AutoConnectOnStart.doneThisProcess && !now,
            nativeWireless = settings.wifiConnectionMode == 3,
            wirelessAllowed = WirelessScopePolicy.allowsWireless(settings.connectionModes),
            sessionActive = app.commManager.isConnected,
            phone = phone,
        )
        if (!go || phone == null) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) return
        AutoConnectOnStart.markDone()
        viewLifecycleOwner.lifecycleScope.launch {
            // A moment for the service to arm the wireless route after the app came up.
            if (!now) delay(3000)
            if (app.commManager.isConnected || !isAdded) return@launch
            // The user got there first: one press is enough.
            if (!now && AutoConnectOnStart.userPressedConnect) return@launch
            AppLog.i("AutoConnect: pressing Connect phone automatically for the last phone.")
            (activity as? MainActivity)?.beginAutoConnect(
                "automatic on start", MainActivity.ConnectionUiMode.PILL,
                getString(R.string.autoconnect_status))
            ContextCompat.startForegroundService(ctx, Intent(ctx, AapService::class.java).apply {
                action = AapService.ACTION_NATIVE_AA_POKE
                putExtra(AapService.EXTRA_MAC, phone)
            })
        }
    }

    /** The header pill for a newer BLYD: found, downloading, or ready to install. Opens About. */
    private fun renderUpdate(root: View, state: com.andrerinas.openheadunit.utils.update.UpdateState) {
        val pill = root.findViewById<MaterialButton>(R.id.update_button) ?: return
        val version = when (state) {
            is com.andrerinas.openheadunit.utils.update.UpdateState.Available -> state.version
            is com.andrerinas.openheadunit.utils.update.UpdateState.Downloading -> state.version
            is com.andrerinas.openheadunit.utils.update.UpdateState.ReadyToInstall -> state.version
            else -> null
        }
        pill.visibility = if (version != null) View.VISIBLE else View.GONE
        if (version != null) pill.text = getString(R.string.home_update_available, version)
    }

    /** Draws the wireless checklist: one line per step, then the first problem and its fix. */
    private fun renderChecklist(root: View, state: WirelessStatus.State) {
        val box = root.findViewById<LinearLayout>(R.id.wireless_checklist) ?: return
        val nativeMode = app.settings.wifiConnectionMode == 3
        box.visibility = if (nativeMode) View.VISIBLE else View.GONE
        if (!nativeMode) return
        val ctx = requireContext()
        val ok = ContextCompat.getColor(ctx, R.color.da_accent)
        val muted = ContextCompat.getColor(ctx, R.color.da_muted)
        val bad = ContextCompat.getColor(ctx, R.color.bl_warning)
        val steps = root.findViewById<LinearLayout>(R.id.wireless_steps)
        steps.removeAllViews()
        for (step in WirelessStatus.Step.values()) {
            val s = state.steps[step] ?: WirelessStatus.StepState.PENDING
            steps.addView(TextView(ctx).apply {
                val mark = when (s) {
                    WirelessStatus.StepState.OK -> "✓"
                    WirelessStatus.StepState.FAILED -> "✗"
                    WirelessStatus.StepState.PENDING -> "•"
                }
                text = "$mark  ${getString(WirelessStatusText.of(step))}"
                textSize = 15f
                setPadding(0, 4, 0, 4)
                setTextColor(when (s) {
                    WirelessStatus.StepState.OK -> ok
                    WirelessStatus.StepState.FAILED -> bad
                    WirelessStatus.StepState.PENDING -> muted
                })
            })
            // Which network and band: the band decides how smooth the picture can be.
            if (step == WirelessStatus.Step.NETWORK_READY && state.networkDetail != null) {
                steps.addView(TextView(ctx).apply {
                    text = state.networkDetail
                    textSize = 13f
                    setPadding((24 * resources.displayMetrics.density).toInt(), 0, 0, 4)
                    setTextColor(muted)
                })
            }
        }
        val problemView = root.findViewById<TextView>(R.id.wireless_problem)
        val fix = root.findViewById<MaterialButton>(R.id.wireless_fix)
        val problem = state.problems.firstOrNull()
        val advice = state.advice
        if (problem == null && advice != null) {
            // Nothing stops the connection, but the link it runs on is a slow one and the driver
            // can change that: say so in the same place a problem would be, with its own button.
            problemView.visibility = View.VISIBLE
            problemView.setText(WirelessStatusText.of(advice))
            problemView.setTextColor(bad)
            fix.visibility = View.VISIBLE
            fix.setText(WirelessStatusText.actionOf(advice))
            val intent = WirelessStatusText.fixIntent(advice)
            fix.setOnClickListener { openSettings(intent) }
            if (!adviceBroughtIntoView) {
                adviceBroughtIntoView = true
                // After the layout pass that makes room for it.
                fix.postDelayed({
                    if (view != null && fix.isShown) {
                        val below = (16 * resources.displayMetrics.density).toInt()
                        fix.requestRectangleOnScreen(android.graphics.Rect(0, 0, fix.width, fix.height + below), false)
                    }
                }, 300L)
            }
            return
        }
        fix.setText(R.string.wireless_checklist_fix)
        if (problem == null) {
            val idle = state.steps.values.all { it == WirelessStatus.StepState.PENDING }
            problemView.visibility = if (idle) View.VISIBLE else View.GONE
            problemView.setText(R.string.wireless_checklist_all_clear)
            problemView.setTextColor(muted)
            fix.visibility = View.GONE
            return
        }
        problemView.visibility = View.VISIBLE
        problemView.setText(WirelessStatusText.of(problem))
        problemView.setTextColor(bad)
        val intent = WirelessStatusText.fixIntent(problem, ctx.packageName)
        fix.visibility = if (intent != null) View.VISIBLE else View.GONE
        fix.setOnClickListener {
            if (intent == null) return@setOnClickListener
            openSettings(intent)
        }
    }

    /** Opens a settings page, or the settings app itself on a unit that has no such page. */
    private fun openSettings(intent: Intent) {
        try { startActivity(intent) } catch (_: android.content.ActivityNotFoundException) {
            startActivity(Intent(android.provider.Settings.ACTION_SETTINGS))
        }
    }

    private fun openProjection() {
        startActivity(AapProjectionActivity.intent(requireContext()).apply {
            putExtra(AapProjectionActivity.EXTRA_FOCUS, true)
        })
    }

    private fun selectPhone() {
        val adapter = BluetoothHelper.getBluetoothAdapter(requireContext())
        try {
            if (adapter == null || !adapter.isEnabled) {
                showBluetoothHelp(R.string.da_bluetooth_off)
                return
            }
            val devices = adapter.bondedDevices.orEmpty().sortedBy { it.name ?: it.address }
            if (devices.isEmpty()) {
                showBluetoothHelp(R.string.da_no_paired)
                return
            }
            activeDialog?.dismiss()
            activeDialog = MaterialAlertDialogBuilder(requireContext(), R.style.DarkAlertDialog)
                .setTitle(R.string.da_connect)
                .setItems(devices.map { it.name ?: getString(R.string.da_device) }.toTypedArray()) { _, index ->
                    val device = devices[index]
                    AutoConnectOnStart.rememberPhone(requireContext(), device.address)
                    AutoConnectOnStart.noteUserPressedConnect()
                    // The button explicitly selects native wireless AA, including on upgrades
                    // from upstream installations that used the phone helper. It is also a choice
                    // of WiFi, so add it to the connection types; otherwise the USB-only gate
                    // would keep the route the user just asked for down.
                    app.settings.wifiConnectionMode = 3
                    if (!WirelessScopePolicy.allowsWireless(app.settings.connectionModes)) {
                        app.settings.connectionModes =
                            app.settings.connectionModes + Settings.ConnectionMode.WIFI
                    }
                    (activity as? MainActivity)?.beginAutoConnect(
                        "manual native wireless", MainActivity.ConnectionUiMode.PILL)
                    ContextCompat.startForegroundService(requireContext(), Intent(requireContext(), AapService::class.java).apply {
                        action = AapService.ACTION_NATIVE_AA_POKE
                        putExtra(AapService.EXTRA_MAC, device.address)
                    })
                }
                .setNeutralButton(R.string.da_pair) { _, _ -> openBluetoothSettings() }
                .setNegativeButton(R.string.cancel, null)
                .show()
        } catch (_: SecurityException) {
            showBluetoothHelp(R.string.bt_permission_denied)
        }
    }

    private fun showBluetoothHelp(message: Int) {
        activeDialog?.dismiss()
        activeDialog = MaterialAlertDialogBuilder(requireContext(), R.style.DarkAlertDialog)
            .setTitle(R.string.da_pair).setMessage(message)
            .setPositiveButton(R.string.da_system_settings) { _, _ -> openBluetoothSettings() }
            .setNegativeButton(R.string.cancel, null).show()
    }

    private fun openBluetoothSettings() {
        try { startActivity(Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS)) }
        catch (_: android.content.ActivityNotFoundException) {
            startActivity(Intent(android.provider.Settings.ACTION_SETTINGS))
        }
    }

    override fun onResume() {
        super.onResume()
        carWifiMayHaveChanged()
    }

    /**
     * The driver may be coming back from the car's Wi-Fi settings, where the advice sent them. If
     * the car's own Wi-Fi is off that 2.4 GHz network now, the advice is no longer true, and the
     * service is told: it can make a Wi-Fi Direct network again that asks for 5 GHz.
     */
    private fun carWifiMayHaveChanged() {
        val state = WirelessStatus.state.value
        if (state.advice != WirelessStatus.Advice.CAR_WIFI_ON_24GHZ) return
        val ctx = context ?: return
        if (com.andrerinas.openheadunit.utils.CarWifiStation.is24Ghz(com.andrerinas.openheadunit.utils.CarWifiStation.mhz(ctx))) return
        WirelessStatus.clearAdvice()
        try {
            ctx.startService(
                Intent(ctx, com.andrerinas.openheadunit.aap.AapService::class.java)
                    .setAction(com.andrerinas.openheadunit.aap.AapService.ACTION_CAR_WIFI_CHANGED)
            )
        } catch (e: Exception) {
            com.andrerinas.openheadunit.utils.AppLog.w("Home: could not tell the service that the car's Wi-Fi changed: ${e.message}")
        }
    }

    override fun onPause() {
        activeDialog?.dismiss()
        activeDialog = null
        super.onPause()
    }

    override fun onDestroyView() {
        refreshDashboardMapLine = null
        adviceBroughtIntoView = false
        super.onDestroyView()
    }

    companion object {
        // Retained for existing automation entry points; self projection has no standby control.
        var forceSelfModeLaunch = false
        fun resetAutoStart() { forceSelfModeLaunch = false }
    }
}
