package com.andrerinas.openheadunit.main

import android.content.Intent
import android.os.Build
import android.os.Bundle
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
