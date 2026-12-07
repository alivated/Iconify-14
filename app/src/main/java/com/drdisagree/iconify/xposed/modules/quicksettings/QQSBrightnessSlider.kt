package com.drdisagree.iconify.xposed.modules.quicksettings

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Resources
import android.net.Uri
import android.provider.Settings
import android.util.ArrayMap
import android.util.ArraySet
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import com.drdisagree.iconify.data.common.Const.SYSTEMUI_PACKAGE
import com.drdisagree.iconify.data.common.Preferences.QQS_BRIGHTNESS_SLIDER_BOTTOM
import com.drdisagree.iconify.data.common.Preferences.QQS_BRIGHTNESS_SLIDER_SWITCH
import com.drdisagree.iconify.xposed.HookEntry
import com.drdisagree.iconify.xposed.ModPack
import com.drdisagree.iconify.xposed.modules.extras.utils.toolkit.XposedHook.Companion.findClass
import com.drdisagree.iconify.xposed.modules.extras.utils.toolkit.callMethod
import com.drdisagree.iconify.xposed.modules.extras.utils.toolkit.callMethodSilently
import com.drdisagree.iconify.xposed.modules.extras.utils.toolkit.getFieldSilently
import com.drdisagree.iconify.xposed.modules.extras.utils.toolkit.hookConstructor
import com.drdisagree.iconify.xposed.modules.extras.utils.toolkit.hookMethod
import com.drdisagree.iconify.xposed.modules.extras.utils.toolkit.log
import com.drdisagree.iconify.xposed.modules.extras.utils.toolkit.setField
import com.drdisagree.iconify.xposed.modules.extras.utils.toolkit.setFieldSilently
import com.drdisagree.iconify.xposed.utils.SystemUtils
import com.drdisagree.iconify.xposed.utils.XPrefs.Xprefs
import de.robv.android.xposed.XposedHelpers.callStaticMethod
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam
import java.util.concurrent.ConcurrentHashMap

@SuppressLint("DiscouragedApi")
class QQSBrightnessSlider(context: Context) : ModPack(context) {

    private var qqsBrightnessEnabled = false
    private var brightnessSliderOnBottom = false

    private var brightnessSliderFactory: Any? = null
    private var brightnessControllerFactory: Any? = null
    private var mBrightnessMirrorController: Any? = null
    private var mTunerService: Any? = null
    private var qsPanelController: Any? = null
    private var qqspc: Any? = null
    private var mBrightnessController: Any? = null
    private var mBrightnessMirrorHandler: Any? = null
    private var qqsBrightnessSliderView: View? = null
    private var qqsBrightnessSliderController: Any? = null
    private var duringSliderPlacement = false

    private val collectedFields = ArrayList<Int>()
    private var brightnessMirrorHandlerClass: Class<*>? = null
    private var brightnessControllerClass: Class<*>? = null
    private var dejankUtilsClass: Class<*>? = null

    override fun updatePrefs(vararg key: String) {
        Xprefs.apply {
            qqsBrightnessEnabled = getBoolean(QQS_BRIGHTNESS_SLIDER_SWITCH, false)
            brightnessSliderOnBottom = getBoolean(QQS_BRIGHTNESS_SLIDER_BOTTOM, false)
        }

        if (key.isNotEmpty()) {
            when (key[0]) {
                QQS_BRIGHTNESS_SLIDER_SWITCH,
                QQS_BRIGHTNESS_SLIDER_BOTTOM -> {
                    setQSVisibility()
                    setQQSVisibility()
                }
            }
        }
    }

    override fun handleLoadPackage(loadPackageParam: LoadPackageParam) {
        if (loadPackageParam.packageName != SYSTEMUI_PACKAGE || HookEntry.isChildProcess) return

        val qsPanelControllerClass = findClass("$SYSTEMUI_PACKAGE.qs.QSPanelController")
        brightnessMirrorHandlerClass =
            findClass("$SYSTEMUI_PACKAGE.settings.brightness.BrightnessMirrorHandler")
        val quickQSPanelControllerClass =
            findClass("$SYSTEMUI_PACKAGE.qs.QuickQSPanelController")
        val qsPanelControllerBaseClass =
            findClass("$SYSTEMUI_PACKAGE.qs.QSPanelControllerBase")
        val centralSurfacesImplClass = findClass(
            "$SYSTEMUI_PACKAGE.statusbar.phone.CentralSurfacesImpl",
            suppressError = true
        )
        val qsPanelClass = findClass("$SYSTEMUI_PACKAGE.qs.QSPanel")
        val brightnessSliderControllerClass = findClass(
            "$SYSTEMUI_PACKAGE.settings.brightness.BrightnessSliderController"
        )
        val brightnessSliderViewClass = findClass(
            "$SYSTEMUI_PACKAGE.settings.brightness.BrightnessSliderView"
        )

        dejankUtilsClass = findClass("$SYSTEMUI_PACKAGE.DejankUtils", suppressError = true)
        brightnessControllerClass =
            findClass("$SYSTEMUI_PACKAGE.settings.brightness.BrightnessController")

        brightnessSliderViewClass
            .hookMethod("dispatchTouchEvent")
            .runBefore { param ->
                val sliderController = qqsBrightnessSliderController
                if (qqsBrightnessSliderView != null &&
                    param.thisObject == qqsBrightnessSliderView &&
                    sliderController != null
                ) {
                    sliderController.callMethodSilently("mirrorTouchEvent", param.args[0])
                }
            }

        qsPanelClass
            .hookMethod("switchToParent")
            .runAfter {
                try {
                    setQSVisibility()
                    setQQSVisibility()
                } catch (_: Throwable) {
                }
            }

        brightnessSliderControllerClass
            .hookMethod("onViewDetached")
            .runBefore { param ->
                if (duringSliderPlacement) {
                    param.result = null
                }
            }

        centralSurfacesImplClass
            .hookConstructor()
            .runAfter { param ->
                Thread {
                    try {
                        while (mBrightnessMirrorController == null) {
                            SystemUtils.sleep(500)
                            mBrightnessMirrorController =
                                param.thisObject.getFieldSilently("mBrightnessMirrorController")
                        }
                        dataCollected(2)
                    } catch (_: Throwable) {
                    }
                }.start()
            }

        qsPanelClass
            .hookMethod("setBrightnessViewMargin")
            .runBefore { param ->
                val brightnessView = param.thisObject.getFieldSilently("mBrightnessView") as? View
                setSliderMargins(brightnessView)
                param.result = null
            }

        qsPanelControllerBaseClass
            .hookMethod("setTiles")
            .runAfter {
                setQSVisibility()
                setQQSVisibility()
            }

        qsPanelControllerClass
            .hookConstructor()
            .runAfter { param ->
                qsPanelController = param.thisObject

                if (param.args.size > 12) {
                    brightnessControllerFactory = param.args[11]
                    brightnessSliderFactory = param.args[12]
                }
                mTunerService = param.thisObject.getFieldSilently("mTunerService")

                dataCollected(0)
                setQSVisibility()
            }

        quickQSPanelControllerClass
            .hookMethod("onInit")
            .runAfter { param ->
                qqspc = param.thisObject
                dataCollected(1)
            }

        quickQSPanelControllerClass
            .hookMethod("onViewAttached")
            .runBefore {
                try {
                    mBrightnessMirrorHandler?.callMethodSilently("onQsPanelDettached")
                    mBrightnessController?.callMethodSilently("unregisterCallbacks")
                } catch (_: Throwable) {
                }
            }
    }

    private fun dataCollected(id: Int) {
        if (!collectedFields.contains(id)) {
            collectedFields.add(id)
        }

        if (collectedFields.size == 3) {
            Thread {
                try {
                    SystemUtils.sleep(5000)
                    createQQSBrightness()
                } catch (throwable: Throwable) {
                    log(this@QQSBrightnessSlider, throwable)
                }
            }.start()
        }
    }

    private fun setSliderMargins(slider: View?) {
        if (slider == null) return

        try {
            val res: Resources = mContext.resources
            val lp = slider.layoutParams as? ViewGroup.MarginLayoutParams ?: return

            val offsetId = res.getIdentifier(
                "rounded_slider_boundary_offset",
                "dimen",
                mContext.packageName
            )
            val offset = if (offsetId != 0) res.getDimensionPixelSize(offsetId) else 0

            val topId = res.getIdentifier(
                "qs_brightness_margin_top",
                "dimen",
                mContext.packageName
            )
            val bottomId = res.getIdentifier(
                "qs_brightness_margin_bottom",
                "dimen",
                mContext.packageName
            )

            val top = (if (topId != 0) res.getDimensionPixelSize(topId) else 0) - offset
            val bottom = (if (bottomId != 0) res.getDimensionPixelSize(bottomId) else 0) - offset

            lp.topMargin = if (brightnessSliderOnBottom) bottom else top
            lp.bottomMargin = if (brightnessSliderOnBottom) top else bottom
            slider.layoutParams = lp
        } catch (_: Throwable) {
        }
    }

    private fun setBrightnessView(qsPanelView: ViewGroup, brightnessView: View, isQQS: Boolean) {
        val currentBrightnessView = qsPanelView.getFieldSilently("mBrightnessView") as? View
        duringSliderPlacement = true

        if (currentBrightnessView != null) {
            qsPanelView.removeView(currentBrightnessView)
            val startIndex = qsPanelView.getFieldSilently("mMovableContentStartIndex") as? Int
            if (startIndex != null) {
                qsPanelView.setFieldSilently("mMovableContentStartIndex", startIndex - 1)
            }
        }

        try {
            (brightnessView.parent as? ViewGroup)?.removeView(brightnessView)
        } catch (_: Throwable) {
        }

        val targetIndex = if (brightnessSliderOnBottom) {
            if (isQQS) 2 else 1
        } else {
            0
        }

        val safeIndex = targetIndex.coerceIn(0, qsPanelView.childCount)
        qsPanelView.addView(brightnessView, safeIndex)

        qsPanelView.setFieldSilently("mBrightnessView", brightnessView)
        setSliderMargins(brightnessView)

        val updatedIndex = qsPanelView.getFieldSilently("mMovableContentStartIndex") as? Int
        if (updatedIndex != null) {
            qsPanelView.setFieldSilently("mMovableContentStartIndex", updatedIndex + 1)
        }

        duringSliderPlacement = false
    }

    private fun setQSVisibility() {
        try {
            val panelController = qsPanelController ?: return
            val mView = panelController.getFieldSilently("mView") as? ViewGroup ?: return

            mView.post {
                val mBrightnessView = mView.getFieldSilently("mBrightnessView") as? View ?: return@post
                try {
                    setBrightnessView(mView, mBrightnessView, false)
                } catch (_: Throwable) {
                }
            }
        } catch (_: Throwable) {
        }
    }

    private fun setQQSVisibility() {
        if (mBrightnessMirrorHandler == null) return

        val quickQSPanel = qqspc?.getFieldSilently("mView") as? ViewGroup ?: return
        val sliderView = qqsBrightnessSliderView ?: return

        quickQSPanel.post {
            try {
                if (qqsBrightnessEnabled) {
                    setBrightnessView(quickQSPanel, sliderView, true)
                } else {
                    (sliderView.parent as? ViewGroup)?.removeView(sliderView)
                }
            } catch (_: Throwable) {
            }
        }
    }

    private fun createQQSBrightness() {
        val panelController = qsPanelController ?: return
        val quickQSPanel = qqspc?.getFieldSilently("mView") as? ViewGroup ?: return
        val mView = panelController.getFieldSilently("mView") as? View ?: return

        quickQSPanel.post {
            try {
                val sliderController = brightnessSliderFactory?.callMethod(
                    "create",
                    mView.context,
                    quickQSPanel
                ) ?: return@post

                qqsBrightnessSliderController = sliderController
                qqsBrightnessSliderView = sliderController.getFieldSilently("mView") as? View

                if (!makeBrightnessController(sliderController)) {
                    return@post
                }

                try {
                    val mirrorHandlerCtor = brightnessMirrorHandlerClass?.constructors?.firstOrNull()
                    mBrightnessMirrorHandler = mirrorHandlerCtor?.newInstance(mBrightnessController)
                } catch (_: Throwable) {
                }

                mTunerService?.let { addTunable(it, quickQSPanel, QS_SHOW_BRIGHTNESS) }
                mBrightnessMirrorHandler?.let { handler ->
                    setController(handler, mBrightnessMirrorController)
                }

                mBrightnessController?.let { registerCallbacks(it) }

                sliderController.javaClass.methods
                    .firstOrNull { it.name.startsWith("init") }
                    ?.invoke(sliderController)

                mBrightnessMirrorHandler?.let { onQsPanelAttached(it) }
                setQQSVisibility()
            } catch (throwable: Throwable) {
                log(this@QQSBrightnessSlider, throwable)
            }
        }
    }

    private fun makeBrightnessController(sliderController: Any): Boolean {
        mBrightnessController = null
        val factory = brightnessControllerFactory ?: return false

        // Android 14 QPR1+
        mBrightnessController = factory.callMethodSilently("create", sliderController)

        // Android 13 QPR3 fallback
        if (mBrightnessController == null) {
            try {
                mBrightnessController = brightnessControllerClass?.constructors?.firstOrNull()?.newInstance(
                    factory.getFieldSilently("mContext"),
                    sliderController,
                    factory.getFieldSilently("mUserTracker"),
                    factory.getFieldSilently("mDisplayTracker"),
                    factory.getFieldSilently("mMainExecutor"),
                    factory.getFieldSilently("mBackgroundHandler")
                )
            } catch (_: Throwable) {
            }
        }

        // Android 13 QPR2 fallback
        if (mBrightnessController == null) {
            try {
                mBrightnessController = brightnessControllerClass?.constructors?.firstOrNull()?.newInstance(
                    factory.getFieldSilently("mContext"),
                    sliderController,
                    factory.getFieldSilently("mUserTracker"),
                    factory.getFieldSilently("mMainExecutor"),
                    factory.getFieldSilently("mBackgroundHandler")
                )
            } catch (_: Throwable) {
            }
        }

        // Android 13 QPR1 fallback
        if (mBrightnessController == null) {
            try {
                mBrightnessController = brightnessControllerClass?.constructors?.firstOrNull()?.newInstance(
                    factory.getFieldSilently("mContext"),
                    sliderController,
                    factory.getFieldSilently("mBroadcastDispatcher"),
                    factory.getFieldSilently("mBackgroundHandler")
                )
            } catch (_: Throwable) {
            }
        }

        // Custom ROM fallback with icon view
        if (mBrightnessController == null) {
            try {
                val icon = sliderController.callMethodSilently("getIconView") as? ImageView
                if (icon != null) {
                    mBrightnessController = factory.callMethodSilently("create", icon, sliderController)
                }
            } catch (_: Throwable) {
            }
        }

        return mBrightnessController != null
    }

    private fun onQsPanelAttached(mirrorHandler: Any) {
        val mirrorController = mirrorHandler.getFieldSilently("mirrorController")
        val listener = mirrorHandler.getFieldSilently("brightnessMirrorListener")
        if (mirrorController != null && listener != null) {
            mirrorController.callMethodSilently("addCallback", listener)
        }
    }

    private fun registerCallbacks(brightnessController: Any) {
        val bgHandler = brightnessController.getFieldSilently("mBackgroundHandler")
        val startRunnable = brightnessController.getFieldSilently("mStartListeningRunnable")
        if (bgHandler != null && startRunnable != null) {
            bgHandler.callMethodSilently("post", startRunnable)
        }
    }

    private fun setController(mirrorHandler: Any, mirrorController: Any?) {
        val currentMirrorController = mirrorHandler.getFieldSilently("mirrorController")
        val currentListener = mirrorHandler.getFieldSilently("brightnessMirrorListener")
        if (currentMirrorController != null && currentListener != null) {
            currentMirrorController.callMethodSilently("removeCallback", currentListener)
        }

        mirrorHandler.setField("mirrorController", mirrorController)

        if (mirrorController != null) {
            val listener = mirrorHandler.getFieldSilently("brightnessMirrorListener")
            if (listener != null) {
                @Suppress("UNCHECKED_CAST")
                val listeners =
                    mirrorController.getFieldSilently("mBrightnessMirrorListeners") as? ArraySet<Any>
                listeners?.add(listener)
            }

            mirrorHandler.getFieldSilently("brightnessController")?.let { controller ->
                setMirror(controller, mirrorController)
            }
        }
    }

    private fun setMirror(brightnessController: Any, mirrorController: Any) {
        val sliderController = brightnessController.getFieldSilently("mControl") ?: return
        sliderController.setFieldSilently("mMirrorController", mirrorController)

        val toggleSlider = mirrorController.getFieldSilently("mToggleSliderController")
        sliderController.setFieldSilently("mMirror", toggleSlider)

        if (toggleSlider != null) {
            val toggleView = toggleSlider.getFieldSilently("mView")
            val slider = toggleView?.getFieldSilently("mSlider")
            if (slider != null) {
                val maxVal = slider.callMethodSilently("getMax")
                val progressVal = slider.callMethodSilently("getProgress")
                if (maxVal != null) toggleSlider.callMethodSilently("setMax", maxVal)
                if (progressVal != null) toggleSlider.callMethodSilently("setValue", progressVal)
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun addTunable(service: Any, tunable: Any, key: String) {
        try {
            val tunableLookup =
                service.getFieldSilently("mTunableLookup") as? ConcurrentHashMap<String, MutableSet<Any>>
            tunableLookup?.computeIfAbsent(key) { ArraySet() }?.add(tunable)

            val uri: Uri = Settings.Secure.getUriFor(key)
            val listeningUris =
                service.getFieldSilently("mListeningUris") as? ArrayMap<Uri, String>
            if (listeningUris != null && !listeningUris.containsKey(uri)) {
                listeningUris[uri] = key
                service.getFieldSilently("mContentResolver")?.callMethodSilently(
                    "registerContentObserver",
                    uri,
                    false,
                    service.getFieldSilently("mObserver"),
                    service.getFieldSilently("mCurrentUser")
                )
            }

            val resolver = service.getFieldSilently("mContentResolver")
            val currentUser = service.getFieldSilently("mCurrentUser")
            val runnable = Runnable {
                callStaticMethod(
                    Settings.Secure::class.java,
                    "getStringForUser",
                    resolver,
                    key,
                    currentUser
                )
            }

            val value = dejankUtilsClass?.let {
                callStaticMethod(it, "whitelistIpcs", runnable) as? String
            }

            tunable.callMethodSilently("onTuningChanged", key, value)
        } catch (_: Throwable) {
        }
    }

    companion object {
        private const val QS_SHOW_BRIGHTNESS = "qs_show_brightness"
    }
}
