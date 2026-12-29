/*
 *  This file is part of Omega Launcher
 *  Copyright (c) 2021   Omega Launcher Team
 *
 *  This program is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as
 *  published by the Free Software Foundation, either version 3 of the
 *  License, or (at your option) any later version.
 *
 *  This program is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *  along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.neoapps.neolauncher.icons

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageItemInfo
import android.content.res.Resources
import android.graphics.drawable.Drawable
import android.os.UserHandle
import android.util.ArrayMap
import android.util.Log
import com.android.launcher3.R
import com.android.launcher3.dagger.ApplicationContext
import com.android.launcher3.dagger.LauncherAppSingleton
import com.android.launcher3.graphics.ThemeManager
import com.android.launcher3.icons.ClockDrawableWrapper
import com.android.launcher3.icons.LauncherIconProvider
import com.android.launcher3.util.ComponentKey
import com.neoapps.neolauncher.data.IconOverrideRepository
import com.neoapps.neolauncher.iconpack.IconEntry
import com.neoapps.neolauncher.iconpack.IconPackProvider
import com.neoapps.neolauncher.iconpack.IconType
import com.neoapps.neolauncher.preferences.NeoPrefs
import com.neoapps.neolauncher.util.isPackageInstalled
import org.xmlpull.v1.XmlPullParser
import javax.inject.Inject

@LauncherAppSingleton
class CustomIconProvider @JvmOverloads @Inject constructor(
    @ApplicationContext private val context: Context,
    private val themeManager: ThemeManager
) : LauncherIconProvider(context, themeManager) {

    private val prefs = NeoPrefs.getInstance()
    private val iconPackPref = prefs.profileIconPack
    private val themedIconsEnabled get() = prefs.profileThemedIcons.getValue()
    private val iconPackProvider = IconPackProvider.INSTANCE.get(context)
    private val overrideRepo = IconOverrideRepository.INSTANCE.get(context)
    private var themeMapName: String = ""
    private var mThemedIconMap: Map<String, ThemeData>? = null
    private val iconPack
        get() = iconPackProvider.getIconPack(iconPackPref.getValue())?.apply { loadBlocking() }
    private val themeMap: Map<String, ThemeData>
        get() {
            if (!themedIconsEnabled) {
                mThemedIconMap = DISABLED_MAP
            } else if (mThemedIconMap == null || mThemedIconMap === DISABLED_MAP) {
                mThemedIconMap = getThemedIconMap()
            }
            return mThemedIconMap!!
        }
    private val supportsIconTheme get() = themeMap != DISABLED_MAP

    init {
        if (themeManager.isMonoThemeEnabled != themedIconsEnabled) {
            themeManager.isMonoThemeEnabled = themedIconsEnabled
        }
        setIconThemeSupported(themedIconsEnabled)
    }

    override fun getThemedIconMap(): MutableMap<String, ThemeData> {
        val cached = mThemedIconMap
        if (!themedIconsEnabled) {
            mThemedIconMap = DISABLED_MAP
            return mutableMapOf()
        }
        if (cached is ArrayMap<String, ThemeData>) {
            return cached
        }

        val themedIconMap = ArrayMap<String, ThemeData>()

        fun ArrayMap<String, ThemeData>.updateFromResources(
            resources: Resources,
            packageName: String,
        ) {
            try {
                @SuppressLint("DiscouragedApi")
                val xmlId = resources.getIdentifier("grayscale_icon_map", "xml", packageName)
                if (xmlId != 0) {
                    val parser = resources.getXml(xmlId)
                    val depth = parser.depth
                    var type: Int
                    while (
                        (
                                parser.next()
                                    .also {
                                        type = it
                                    } != XmlPullParser.END_TAG || parser.depth > depth
                                ) &&
                        type != XmlPullParser.END_DOCUMENT
                    ) {
                        if (type != XmlPullParser.START_TAG) continue
                        if (TAG_ICON == parser.name) {
                            val pkg = parser.getAttributeValue(null, ATTR_PACKAGE)
                            val iconId = parser.getAttributeResourceValue(null, ATTR_DRAWABLE, 0)
                            if (iconId != 0 && pkg.isNotEmpty()) {
                                this[pkg] = ThemeData(resources, iconId)
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Unable to parse icon map.", e)
            }
        }

        themedIconMap.updateFromResources(
            resources = context.resources,
            packageName = context.packageName,
        )

        if (themeMapName.isNotEmpty() &&
            context.packageManager.isPackageInstalled(packageName = themeMapName)
        ) {
            // get the grayscale icon map of the supported icon pack
            themedIconMap.updateFromResources(
                resources = context.packageManager.getResourcesForApplication(themeMapName),
                packageName = themeMapName,
            )
        }

        mThemedIconMap = themedIconMap
        return themedIconMap
    }

    fun setIconThemeSupported(isSupported: Boolean) {
        mThemedIconMap = if (isSupported) null else DISABLED_MAP
    }

    override fun updateSystemState() {
        super.updateSystemState()
        mSystemState += ",${iconPackPref.getValue()},$themedIconsEnabled"
    }
    private fun resolveIconEntry(componentName: ComponentName, user: UserHandle): IconEntry? {
        val componentKey = ComponentKey(componentName, user)
        val overrideItem = overrideRepo.overridesMap[componentKey]
        if (overrideItem != null) {
            return overrideItem.toIconEntry()
        }

        val iconPack = iconPack ?: return null
        val calendarEntry = iconPack.getCalendar(componentName)
        if (calendarEntry != null) {
            return calendarEntry
        }
        return iconPack.getIcon(componentName)
    }

    override fun getIcon(
        info: PackageItemInfo,
        appInfo: ApplicationInfo,
        iconDpi: Int,
    ): Drawable {
        val packageName = appInfo.packageName
        val componentName = if (info is ActivityInfo && !info.name.isNullOrEmpty()) {
            ComponentName(info.packageName, info.name)
        } else {
            context.packageManager.getLaunchIntentForPackage(packageName)?.component
        }
        val user = UserHandle.getUserHandleForUid(appInfo.uid)

        var iconEntry: IconEntry? = null
        if (componentName != null) {
            iconEntry = resolveIconEntry(componentName, user)
        }

        var iconPackEntry = iconEntry
        val themeData = getThemeDataForPackage(packageName)

        if (iconEntry != null && iconEntry.type == IconType.Calendar) {
            iconPackEntry = iconEntry.resolveDynamicCalendar(getDay())
        }

        val iconPackIcon = iconPackEntry?.let { iconPackProvider.getDrawable(it, iconDpi, user) }

        if (themedIconsEnabled) {
            if (iconEntry != null) {
                val clock = iconPackProvider.getClockMetadata(iconEntry)
                if (clock != null || (mClock != null && packageName == mClock.packageName)) {
                    val clockDrawable = ClockDrawableWrapper.forPackage(mContext, packageName, iconDpi)
                    if (clockDrawable != null) {
                        return clockDrawable
                    }
                    if (iconPackIcon != null) {
                        val clockThemedData =
                            ThemeData(context.resources, R.drawable.themed_icon_static_clock)
                        val wrapped = CustomAdaptiveIconDrawable.wrapNonNull(iconPackIcon)
                        if (wrapped is CustomAdaptiveIconDrawable && wrapped.monochrome == null) {
                            return CustomAdaptiveIconDrawable(
                                wrapped.background,
                                wrapped.foreground,
                                clockThemedData.loadPaddedDrawable(),
                            )
                        }
                    }
                } else if (mCalendar != null && packageName == mCalendar.packageName) {
                    loadCalendarDrawable(iconDpi, themeData)?.let { return it }
                }
            }

            if (iconPackIcon != null && themeData != null) {
                val monoDrawable = themeData.loadPaddedDrawable()
                if (monoDrawable != null) {
                    val wrapped = CustomAdaptiveIconDrawable.wrapNonNull(iconPackIcon)
                    if (wrapped is CustomAdaptiveIconDrawable && wrapped.monochrome == null) {
                        return CustomAdaptiveIconDrawable(
                            wrapped.background,
                            wrapped.foreground,
                            monoDrawable,
                        )
                    }
                }
            }
        }

        return iconPackIcon ?: super.getIcon(info, appInfo, iconDpi)
    }

    companion object {
        const val TAG = "CustomIconProvider"
    }
}