package com.andrerinas.openheadunit.main

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings as SystemSettings
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.andrerinas.openheadunit.App
import com.andrerinas.openheadunit.R
import com.andrerinas.openheadunit.hud.ClusterMapConfig
import com.andrerinas.openheadunit.hud.ClusterTestPicture
import com.andrerinas.openheadunit.hud.DashboardMap
import com.andrerinas.openheadunit.hud.DiLink51ClusterMonitor
import com.andrerinas.openheadunit.main.settings.SettingItem
import com.andrerinas.openheadunit.main.settings.SettingsAdapter
import com.andrerinas.openheadunit.utils.AppLog
import com.andrerinas.openheadunit.utils.AppPermissions
import com.andrerinas.openheadunit.utils.Settings
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * The map behind the wheel on a page of its own, one tap from Settings: the switch the home screen
 * also has, and how the map is drawn. These rows used to sit deep in the Advanced list of "Display
 * and performance" and waited for Save.
 *
 * Everything is stored as it is chosen. The switch acts at once where the session that is up
 * allows it ([DashboardMap.onSwitched]); how the map is drawn is told to the phone when a
 * connection starts, so those choices count from the next one. None of it depends on how the phone
 * is connected.
 */
class DashboardMapFragment : Fragment() {
    private lateinit var settings: Settings
    private lateinit var list: RecyclerView
    private val adapter = SettingsAdapter()

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(R.layout.fragment_dashboard_map, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        settings = App.provide(requireContext()).settings
        view.findViewById<MaterialToolbar>(R.id.toolbar).setNavigationOnClickListener {
            // Opened straight from the home screen there may be nothing to go back to.
            if (!findNavController().navigateUp()) requireActivity().finish()
        }
        list = view.findViewById(R.id.recycler_view)
        list.layoutManager = LinearLayoutManager(requireContext())
        list.adapter = adapter
        render()
    }

    override fun onResume() {
        super.onResume()
        // Back from the system's permission screens, or the home switch changed it meanwhile.
        if (view != null) render()
    }

    override fun onStop() {
        // A test picture never outlives the page that asked about it.
        finishTestPicture(seen = null)
        super.onStop()
    }

    // ---- the test picture (hud/ClusterTestPicture) ----

    /** The window the picture is in while the question is up; null when no test is running. */
    private var testWhere: String? = null
    private var testDialog: androidx.appcompat.app.AlertDialog? = null
    private val testHandler = Handler(Looper.getMainLooper())
    private val testTimeout = Runnable { finishTestPicture(seen = null) }

    private fun now(): String =
        java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US).format(java.util.Date())

    private fun record(line: String) {
        settings.dashboardTestResult = line
        AppLog.i("Dashboard test picture: $line")
    }

    private fun tell(messageRes: Int) {
        val context = context ?: return
        MaterialAlertDialogBuilder(context, R.style.DarkAlertDialog)
            .setTitle(R.string.dashboard_test_title)
            .setMessage(messageRes)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    /**
     * Puts the test picture on the dashboard and asks whether it is there. The picture stays until
     * the answer, for [TEST_STAYS_MS] at most, so the driver can change the dashboard's navi mode
     * with it up.
     */
    private fun startTestPicture() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP || testWhere != null) return
        val activity = requireActivity()
        when (val outcome = ClusterTestPicture.show(activity)) {
            is ClusterTestPicture.Outcome.Shown -> {
                testWhere = outcome.where
                testHandler.postDelayed(testTimeout, TEST_STAYS_MS)
                testDialog = MaterialAlertDialogBuilder(activity, R.style.DarkAlertDialog)
                    .setTitle(R.string.dashboard_test_title)
                    .setMessage(R.string.dashboard_test_question)
                    .setPositiveButton(R.string.dashboard_test_yes) { _, _ -> finishTestPicture(seen = true) }
                    .setNegativeButton(R.string.dashboard_test_no) { _, _ -> finishTestPicture(seen = false) }
                    .setOnCancelListener { finishTestPicture(seen = null) }
                    .show()
            }
            is ClusterTestPicture.Outcome.NoDisplay -> {
                record(DashboardMap.TestPicture.notShown(now(), "no dashboard display among ${outcome.displays}"))
                tell(R.string.dashboard_map_unavailable)
            }
            is ClusterTestPicture.Outcome.Refused -> {
                record(DashboardMap.TestPicture.notShown(now(), "every window was refused on ${outcome.where}"))
                tell(R.string.dashboard_test_refused)
            }
        }
    }

    /** Takes the picture down and keeps what the driver said. Does nothing when no test is running. */
    private fun finishTestPicture(seen: Boolean?) {
        val where = testWhere ?: return
        testWhere = null
        testHandler.removeCallbacks(testTimeout)
        testDialog?.let { if (it.isShowing) it.dismiss() }
        testDialog = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) ClusterTestPicture.dismiss()
        record(DashboardMap.TestPicture.shown(now(), where, seen))
        when (seen) {
            true -> tell(R.string.dashboard_test_seen)
            false -> tell(R.string.dashboard_test_not_seen)
            null -> Unit
        }
    }

    private fun render() {
        val context = requireContext()
        val items = mutableListOf<SettingItem>()
        if (!DashboardMap.available(context)) {
            items.add(SettingItem.InfoBanner("dashboardMapUnavailable", R.string.dashboard_map_unavailable))
            adapter.submitList(items)
            return
        }
        val on = settings.clusterMapEnabled
        items.add(SettingItem.ToggleSettingEntry(
            stableId = "dashboardMap",
            nameResId = R.string.dashboard_map_title,
            descriptionResId = R.string.dashboard_map_description,
            isChecked = on,
            onCheckedChanged = { enabled ->
                settings.clusterMapEnabled = enabled
                val now = DashboardMap.onSwitched(context, enabled, App.provide(context).commManager.dashboardAnnounced)
                AppLog.i("DashboardMap: turned ${if (enabled) "on" else "off"} from Settings ($now)")
                if (now == DashboardMap.State.ON_FROM_NEXT_CONNECTION) {
                    Toast.makeText(context, R.string.dashboard_map_reconnect, Toast.LENGTH_LONG).show()
                }
                render()
            }
        ))
        if (on) {
            // What the driver does on the car's side comes first: without it nothing shows.
            items.add(SettingItem.InfoBanner("clusterMapHint", R.string.cluster_map_hint))
        }
        // With the switch on or off: it asks the dashboard, not the phone.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            items.add(SettingItem.SettingEntry(
                stableId = "dashboardTestPicture",
                nameResId = R.string.dashboard_test_title,
                value = getString(R.string.dashboard_test_row_hint),
                onClick = { _ -> startTestPicture() }
            ))
        }
        if (on) {

            // DiLink 5.1 shows the map on a different layer and window per cluster theme.
            // Picked by hand only when the cluster cannot report its theme (no Usage access).
            if (ClusterMapConfig.measured(Build.FINGERPRINT) &&
                !(Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && DiLink51ClusterMonitor.hasAccess(context))) {
                choice(items, "clusterTheme", R.string.cluster_theme,
                    arrayOf(getString(R.string.cluster_theme_scenario), getString(R.string.cluster_theme_map),
                        getString(R.string.cluster_theme_simple)),
                    settings.clusterTheme) { settings.clusterTheme = it }
            }
            items.add(SettingItem.ToggleSettingEntry(
                stableId = "clusterTurnCardOverlay",
                nameResId = R.string.cluster_turn_card_overlay,
                descriptionResId = R.string.cluster_turn_card_overlay_description,
                isChecked = settings.clusterTurnCardOverlay,
                onCheckedChanged = { enabled -> settings.clusterTurnCardOverlay = enabled }
            ))
            choice(items, "clusterMapSize", R.string.cluster_map_size,
                arrayOf(getString(R.string.cluster_map_size_normal), getString(R.string.cluster_map_size_large)),
                settings.clusterMapSize) { settings.clusterMapSize = it }
            choice(items, "clusterMapDetail", R.string.cluster_map_detail,
                arrayOf(getString(R.string.cluster_map_detail_small), getString(R.string.cluster_map_detail_normal),
                    getString(R.string.cluster_map_detail_large), getString(R.string.cluster_map_detail_extra_large)),
                settings.clusterMapDetail) { settings.clusterMapDetail = it }
            choice(items, "clusterMapWidth", R.string.cluster_map_width,
                arrayOf(getString(R.string.cluster_map_width_compact), getString(R.string.cluster_map_width_wide),
                    getString(R.string.cluster_map_width_full)),
                settings.clusterMapWidth) { settings.clusterMapWidth = it }
            marker(items, "clusterMarkerX", R.string.cluster_marker_horizontal, settings.clusterMarkerX,
                ClusterMapConfig.HORIZONTAL_STEPS) { settings.clusterMarkerX = it }
            marker(items, "clusterMarkerY", R.string.cluster_marker_vertical, settings.clusterMarkerY,
                ClusterMapConfig.VERTICAL_STEPS) { settings.clusterMarkerY = it }
            items.add(SettingItem.InfoBanner("dashboardMapAppliesNext", R.string.dashboard_map_applies_next))

            if (!AppPermissions.isOverlayGranted(context)) {
                items.add(SettingItem.InfoBanner("clusterMapOverlayHint", R.string.cluster_map_overlay_hint))
                items.add(SettingItem.ActionButton(
                    stableId = "clusterMapOverlayGrant",
                    textResId = R.string.cluster_map_overlay_grant,
                    onClick = { openOverlaySettings() }
                ))
            }
            // DiLink 5.1 Scenario keeps the side layer up on every cluster card; with Usage
            // access the map follows the cluster and shows only on its map card.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && ClusterMapConfig.measured(Build.FINGERPRINT) &&
                !DiLink51ClusterMonitor.hasAccess(context)) {
                items.add(SettingItem.InfoBanner("clusterUsageAccessHint", R.string.cluster_usage_access_hint))
                items.add(SettingItem.ActionButton(
                    stableId = "clusterUsageAccessGrant",
                    textResId = R.string.cluster_usage_access_grant,
                    onClick = {
                        runCatching { startActivity(Intent(SystemSettings.ACTION_USAGE_ACCESS_SETTINGS)) }.onFailure {
                            Toast.makeText(context, R.string.cluster_map_overlay_unavailable, Toast.LENGTH_LONG).show()
                        }
                    }
                ))
            }
        }
        val scroll = list.layoutManager?.onSaveInstanceState()
        adapter.submitList(items) { scroll?.let { list.layoutManager?.onRestoreInstanceState(it) } }
    }

    /** A row that opens a list to pick one of [labels] from; the pick is stored at once. */
    private fun choice(
        items: MutableList<SettingItem>, id: String, titleRes: Int, labels: Array<String>, current: Int, set: (Int) -> Unit,
    ) {
        val index = current.coerceIn(0, labels.size - 1)
        items.add(SettingItem.SettingEntry(
            stableId = id,
            nameResId = titleRes,
            value = labels[index],
            onClick = { _ ->
                MaterialAlertDialogBuilder(requireContext(), R.style.DarkAlertDialog)
                    .setTitle(titleRes)
                    .setSingleChoiceItems(labels, index) { dialog, which ->
                        set(which)
                        dialog.dismiss()
                        render()
                    }
                    .show()
            }
        ))
    }

    /** The car marker's position inside the map, in steps either side of the centre. */
    private fun marker(
        items: MutableList<SettingItem>, id: String, titleRes: Int, current: Int, steps: IntRange, set: (Int) -> Unit,
    ) {
        val at = current.coerceIn(steps)
        items.add(SettingItem.SliderSettingEntry(
            stableId = id,
            nameResId = titleRes,
            value = if (at == 0) getString(R.string.cluster_marker_centre) else "%+d".format(at),
            sliderValue = at.toFloat(),
            valueFrom = steps.first.toFloat(),
            valueTo = steps.last.toFloat(),
            stepSize = 1f,
            onValueChanged = { value ->
                set(value.toInt())
                render()
            }
        ))
    }

    private companion object {
        /** How long an unanswered test picture stays on the dashboard. */
        const val TEST_STAYS_MS = 120_000L
    }

    private fun openOverlaySettings() {
        val packageUri = android.net.Uri.parse("package:" + requireContext().packageName)
        val opened = runCatching {
            startActivity(Intent(SystemSettings.ACTION_MANAGE_OVERLAY_PERMISSION, packageUri))
        }.isSuccess || runCatching {
            startActivity(Intent(SystemSettings.ACTION_MANAGE_OVERLAY_PERMISSION))
        }.isSuccess
        if (!opened) Toast.makeText(requireContext(), R.string.cluster_map_overlay_unavailable, Toast.LENGTH_LONG).show()
    }
}
