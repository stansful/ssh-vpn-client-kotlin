package com.stansful.sshvpnclient.domain.model

data class AppSettings(
    val showLogsOnMain: Boolean = false,
    val showLogsOnOpenSource: Boolean = false,
    val showLogsOnSmartConnect: Boolean = false,
    val showTerminalOnMain: Boolean = false,
    val themeMode: AppThemeMode = AppThemeMode.SYSTEM,
    val customThemeColors: CustomThemeColors = CustomThemeColors.defaultLight(),
    val vpnMode: VpnMode = VpnMode.PROXY,
    val selectedAppPackages: Set<String> = emptySet(),
    val activeGlobalTab: GlobalTab = GlobalTab.SHADOW_SSH,
    val openSourceConsentVersion: Int = 0,
    val showOpenSourceWarningOnEnter: Boolean = true,
    val openSourceRiskBannerExpanded: Boolean = true,
    val openSourceAutoUpdateEnabled: Boolean = false,
    val smartConnectConsentVersion: Int = 0,
    val showSmartConnectWarningOnEnter: Boolean = true,
    /** Android 13+: the app already asked for POST_NOTIFICATIONS once (it never asks again). */
    val notificationPermissionRequested: Boolean = false,
    /**
     * Name lookups go to a public resolver over HTTPS (RFC 8484) through the tunnel, in every mode.
     * On by default: plain DNS stays the per-query fallback, so turning this on cannot cost a lookup.
     */
    val dnsOverHttps: Boolean = true,
) {
    /**
     * The single "Show connection activity" switch of the redesign. It is on when any of the three
     * legacy per-tab log flags is on; `AppSettingsRepository.setShowConnectionActivity` writes all three.
     */
    val showConnectionActivity: Boolean
        get() = showLogsOnMain || showLogsOnOpenSource || showLogsOnSmartConnect
}

enum class GlobalTab(
    val storageValue: String,
    val label: String,
) {
    SHADOW_SSH("shadow-ssh", "shadow-ssh"),
    SMART_CONNECT("smart-connect", "smart"),
    OPEN_SOURCE("opensource", "opensource");

    companion object {
        fun fromStorageValue(value: String?): GlobalTab {
            return entries.firstOrNull { it.storageValue == value } ?: SHADOW_SSH
        }
    }
}

data class CustomThemeColors(
    val primary: Int,
    val secondary: Int,
    val background: Int,
    val surface: Int,
    val surfaceVariant: Int,
    val onSurface: Int,
    val outline: Int,
    val error: Int,
) {
    companion object {
        fun defaultLight(): CustomThemeColors {
            return CustomThemeColors(
                primary = 0xFF007AFF.toInt(),
                secondary = 0xFF26A69A.toInt(),
                background = 0xFFFFFFFF.toInt(),
                surface = 0xFFFFFFFF.toInt(),
                surfaceVariant = 0xFFE8EDF3.toInt(),
                onSurface = 0xFF101214.toInt(),
                outline = 0xFFCBD3DC.toInt(),
                error = 0xFFBA1A1A.toInt(),
            )
        }

        /** The "shadow" Night tokens (amber · mint on near-black). */
        fun night(): CustomThemeColors {
            return CustomThemeColors(
                primary = 0xFFFFB547.toInt(),
                secondary = 0xFF46E0A8.toInt(),
                background = 0xFF0B0D10.toInt(),
                surface = 0xFF13161B.toInt(),
                surfaceVariant = 0xFF1A1E25.toInt(),
                onSurface = 0xFFF3F1EC.toInt(),
                outline = 0xFF2A303B.toInt(),
                error = 0xFFFF7A6B.toInt(),
            )
        }

        /** The "shadow" Day tokens (warm paper). */
        fun day(): CustomThemeColors {
            return CustomThemeColors(
                primary = 0xFFF5A524.toInt(),
                secondary = 0xFF2BC48A.toInt(),
                background = 0xFFF4F2EE.toInt(),
                surface = 0xFFFFFFFF.toInt(),
                surfaceVariant = 0xFFF1EEE9.toInt(),
                onSurface = 0xFF14161A.toInt(),
                outline = 0xFFD6D1C7.toInt(),
                error = 0xFFC2392B.toInt(),
            )
        }

        /** The pre-redesign dark palette (orange · green on black). */
        fun shadowClassic(): CustomThemeColors {
            return CustomThemeColors(
                primary = 0xFFFF9F1C.toInt(),
                secondary = 0xFF28C76F.toInt(),
                background = 0xFF000000.toInt(),
                surface = 0xFF090909.toInt(),
                surfaceVariant = 0xFF17110A.toInt(),
                onSurface = 0xFFF6F1EA.toInt(),
                outline = 0xFF3A2A18.toInt(),
                error = 0xFFFF6B6B.toInt(),
            )
        }

        /** Deep teal / blue dark palette; all text roles pass WCAG AA on its background. */
        fun ocean(): CustomThemeColors {
            return CustomThemeColors(
                primary = 0xFF5CC8FF.toInt(),
                secondary = 0xFF3DDBB4.toInt(),
                background = 0xFF071A21.toInt(),
                surface = 0xFF0C2530.toInt(),
                surfaceVariant = 0xFF123241.toInt(),
                onSurface = 0xFFE6F4F8.toInt(),
                outline = 0xFF24495A.toInt(),
                error = 0xFFFF8A80.toInt(),
            )
        }
    }
}

enum class AppThemeMode(
    val storageValue: String,
    val label: String,
) {
    SYSTEM("system", "System"),
    LIGHT("light", "Light"),
    DARK("dark", "Dark"),
    CUSTOM("custom", "Custom");

    companion object {
        fun fromStorageValue(value: String?): AppThemeMode {
            return entries.firstOrNull { it.storageValue == value } ?: SYSTEM
        }
    }
}

enum class VpnMode(
    val storageValue: String,
    val label: String,
) {
    PROXY("proxy", "Proxy"),
    SELECTED_APPS("selected-apps", "Selected apps");

    companion object {
        fun fromStorageValue(value: String?): VpnMode {
            return entries.firstOrNull { it.storageValue == value } ?: PROXY
        }
    }
}
