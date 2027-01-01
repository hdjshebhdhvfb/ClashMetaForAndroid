package com.github.kr328.clash.design

import android.content.Context
import android.view.View
import com.github.kr328.clash.design.databinding.DesignSettingsCommonBinding
import com.github.kr328.clash.design.model.Behavior
import com.github.kr328.clash.design.model.DarkMode
import com.github.kr328.clash.design.preference.*
import com.github.kr328.clash.design.store.UiStore
import com.github.kr328.clash.design.util.applyFrom
import com.github.kr328.clash.design.util.bindAppBarElevation
import com.github.kr328.clash.design.util.layoutInflater
import com.github.kr328.clash.design.util.root
import com.github.kr328.clash.service.clash.module.FluidCloud
import com.github.kr328.clash.service.model.FluidCloudPanel
import com.github.kr328.clash.service.model.FluidCloudSpeed
import com.github.kr328.clash.service.store.ServiceStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AppSettingsDesign(
    context: Context,
    uiStore: UiStore,
    srvStore: ServiceStore,
    behavior: Behavior,
    running: Boolean,
    onHideIconChange: (hide: Boolean) -> Unit,
) : Design<AppSettingsDesign.Request>(context) {
    enum class Request {
        ReCreateAllActivities, OpenLiveUpdateSettings
    }

    private val binding = DesignSettingsCommonBinding
        .inflate(context.layoutInflater, context.root, false)

    override val root: View
        get() = binding.root

    init {
        binding.surface = surface

        binding.activityBarLayout.applyFrom(context)

        binding.scrollRoot.bindAppBarElevation(binding.activityBarLayout)

        val screen = preferenceScreen(context) {
            category(R.string.behavior)

            switch(
                value = behavior::autoRestart,
                icon = R.drawable.ic_baseline_restore,
                title = R.string.auto_restart,
                summary = R.string.allow_clash_auto_restart,
            )

            category(R.string.interface_)

            selectableList(
                value = uiStore::darkMode,
                values = DarkMode.values(),
                valuesText = arrayOf(
                    R.string.follow_system_android_10,
                    R.string.always_light,
                    R.string.always_dark
                ),
                icon = R.drawable.ic_baseline_brightness_4,
                title = R.string.dark_mode
            ) {
                listener = OnChangedListener {
                    requests.trySend(Request.ReCreateAllActivities)
                }
            }

            switch(
                value = uiStore::hideAppIcon,
                icon = R.drawable.ic_baseline_hide,
                title = R.string.hide_app_icon_title,
                summary = R.string.hide_app_icon_desc,
            ) {
                listener = OnChangedListener {
                    onHideIconChange(uiStore::hideAppIcon.get())
                }
            }

            switch(
                value = uiStore::hideFromRecents,
                icon = R.drawable.ic_baseline_stack,
                title = R.string.hide_from_recents_title,
                summary = R.string.hide_from_recents_desc,
            ) {
                listener = OnChangedListener {
                    requests.trySend(Request.ReCreateAllActivities)
                }
            }

            category(R.string.service)

            val traffic = switch(
                value = srvStore::dynamicNotification,
                icon = R.drawable.ic_baseline_domain,
                title = R.string.show_traffic,
                summary = R.string.show_traffic_summary
            ) {
                enabled = !running
            }

            if (FluidCloud.isSupported) {
                val cloud = switch(
                    value = srvStore::fluidCloud,
                    icon = R.drawable.ic_baseline_flash_on,
                    title = R.string.fluid_cloud,
                    summary = R.string.fluid_cloud_summary
                ) {
                    enabled = !running
                }

                val panel = selectableList(
                    value = srvStore::fluidCloudPanel,
                    values = FluidCloudPanel.values(),
                    valuesText = arrayOf(
                        R.string.fluid_cloud_panel_latency,
                        R.string.fluid_cloud_panel_traffic
                    ),
                    icon = R.drawable.ic_baseline_view_list,
                    title = R.string.fluid_cloud_panel
                ) { enabled = false }

                val speed = selectableList(
                    value = srvStore::fluidCloudSpeed,
                    values = FluidCloudSpeed.values(),
                    valuesText = arrayOf(
                        R.string.fluid_cloud_speed_both,
                        R.string.fluid_cloud_speed_download,
                        R.string.fluid_cloud_speed_upload
                    ),
                    icon = R.drawable.ic_baseline_swap_vert,
                    title = R.string.fluid_cloud_speed
                ) { enabled = false }

                val updateOptions = OnChangedListener {
                    launch(Dispatchers.Main) {
                        val enabled = withContext(Dispatchers.IO) {
                            srvStore.fluidCloud && srvStore.dynamicNotification
                        }
                        panel.enabled = enabled
                        speed.enabled = enabled
                    }
                }
                traffic.listener = updateOptions
                cloud.listener = updateOptions
                updateOptions.onChanged()

                clickable(
                    title = R.string.live_update_settings,
                    icon = R.drawable.ic_baseline_settings,
                    summary = R.string.live_update_settings_summary
                ) {
                    clicked { requests.trySend(Request.OpenLiveUpdateSettings) }
                }
            }
        }

        binding.content.addView(screen.root)
    }
}
