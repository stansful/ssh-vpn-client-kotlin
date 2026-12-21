package com.stansful.sshvpnclient.domain.repository

import com.stansful.sshvpnclient.domain.model.AppSettings
import com.stansful.sshvpnclient.domain.model.AppThemeMode
import com.stansful.sshvpnclient.domain.model.CustomThemeColors
import com.stansful.sshvpnclient.domain.model.GlobalTab
import com.stansful.sshvpnclient.domain.model.VpnMode
import kotlinx.coroutines.flow.StateFlow

interface AppSettingsRepository {
    val settings: StateFlow<AppSettings>

    fun setShowLogsOnMain(show: Boolean)

    fun setShowLogsOnOpenSource(show: Boolean)

    fun setShowLogsOnSmartConnect(show: Boolean)

    /** Sets the global "Show connection activity" switch (all three per-mode log flags at once). */
    fun setShowConnectionActivity(show: Boolean)

    fun setShowTerminalOnMain(show: Boolean)

    fun setThemeMode(themeMode: AppThemeMode)

    fun setCustomThemeColors(colors: CustomThemeColors)

    fun setVpnMode(vpnMode: VpnMode)

    fun setSelectedAppPackages(packageNames: Set<String>)

    fun setActiveGlobalTab(tab: GlobalTab)

    fun setOpenSourceConsentVersion(version: Int)

    fun setShowOpenSourceWarningOnEnter(show: Boolean)

    fun setOpenSourceRiskBannerExpanded(expanded: Boolean)

    fun setOpenSourceAutoUpdateEnabled(enabled: Boolean)

    fun setSmartConnectConsentVersion(version: Int)

    fun setShowSmartConnectWarningOnEnter(show: Boolean)

    fun setNotificationPermissionRequested(requested: Boolean)

    fun setDnsOverHttps(enabled: Boolean)
}
