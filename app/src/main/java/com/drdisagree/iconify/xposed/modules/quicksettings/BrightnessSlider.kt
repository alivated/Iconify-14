package com.drdisagree.iconify.xposed.modules.quicksettings

import android.content.Context
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.MarginLayoutParams
import com.drdisagree.iconify.data.common.Const.SYSTEMUI_PACKAGE
import com.drdisagree.iconify.data.common.Preferences.QS_BRIGHTNESS_SLIDER_BOTTOM
import com.drdisagree.iconify.data.common.Preferences.QQS_BRIGHTNESS_SLIDER_BOTTOM
import com.drdisagree.iconify.data.common.Preferences.SHOW_QQS_BRIGHTNESS_SLIDER
import com.drdisagree.iconify.xposed.ModPack
import com.drdisagree.iconify.xposed.modules.extras.utils.toolkit.XposedHook.Companion.findClass
import com.drdisagree.iconify.xposed.modules.extras.utils.toolkit.callMethod
import com.drdisagree.iconify.xposed.modules.extras.utils.toolkit.findMethod
import com.drdisagree.iconify.xposed.modules.extras.utils.toolkit.getField
import com.drdisagree.iconify.xposed.modules.extras.utils.toolkit.getFieldSilently
import com.drdisagree.iconify.xposed.modules.extras.utils.toolkit.hookConstructor
import com.drdisagree.iconify.xposed.modules.extras.utils.toolkit.hookMethod
import com.drdisagree.iconify.xposed.modules.extras.utils.toolkit.log
import com.drdisagree.iconify.xposed.modules.extras.utils.toolkit.setField
import com.drdisagree.iconify.xposed.utils.XPrefs.Xprefs
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam

class BrightnessSlider(context: Context) : ModPack(context) {

    private var showQqsBrightnessSlider = false
    private var qsSliderOnBottom = false
    private var qqsSliderOnBottom = false
    private var qsSliderWasMoved = false
    private var isMovingSlider = false

    private var qsPanelController: Any? = null
    private var qqsPanelController: Any? = null
    private var brightnessMirrorController: Any? = null
    private var brightnessControllerFactory: Any? = null
    private var brightnessSliderFactory: Any? = null
    private var tunerService: Any? = null
    private var qqsBrightnessSliderController: Any? = null
    private var qqsBrightnessSliderView: View? = null
    private var qqsBrightnessController: Any? = null
    private var qqsBrightnessMirrorHandler: Any? = null

    override fun updatePrefs(vararg key: String) {
        Xprefs.apply {
            showQqsBrightnessSlider = getBoolean(SHOW_QQS_BRIGHTNESS_SLIDER, false)
            qsSliderOnBottom = getBoolean(QS_BRIGHTNESS_SLIDER_BOTTOM, false)
            qqsSliderOnBottom = getBoolean(QQS_BRIGHTNESS_SLIDER_BOTTOM, false)
        }

        if (key.isNotEmpty()) {
            tryCreateQqsSlider()
            applySliderPlacement()
        }
    }

    override fun handleLoadPackage(loadPackageParam: LoadPackageParam) {
        if (loadPackageParam.packageName != SYSTEMUI_PACKAGE ||
            Build.VERSION.SDK_INT != Build.VERSION_CODES.UPSIDE_DOWN_CAKE
        ) {
            return
        }

        val qsPanelControllerClass = findClass("$SYSTEMUI_PACKAGE.qs.QSPanelController")
        val qsPanelControllerBaseClass =
            findClass("$SYSTEMUI_PACKAGE.qs.QSPanelControllerBase")
        val qqsPanelControllerClass =
            findClass("$SYSTEMUI_PACKAGE.qs.QuickQSPanelController")
        val qsPanelClass = findClass("$SYSTEMUI_PACKAGE.qs.QSPanel")
        val brightnessMirrorControllerClass =
            findClass("$SYSTEMUI_PACKAGE.statusbar.policy.BrightnessMirrorController")
        val brightnessSliderControllerClass =
            findClass("$SYSTEMUI_PACKAGE.settings.brightness.BrightnessSliderController")
        val brightnessSliderViewClass =
            findClass("$SYSTEMUI_PACKAGE.settings.brightness.BrightnessSliderView")

        qsPanelControllerClass
            .hookConstructor()
            .runAfter { param ->
                if (param.args.size <= 12) {
                    if (showQqsBrightnessSlider) {
                        log(this@BrightnessSlider, "QSPanelController brightness factories unavailable")
                    }
                    return@runAfter
                }

                qsPanelController = param.thisObject
                brightnessControllerFactory = param.args[11]
                brightnessSliderFactory = param.args[12]
                tunerService = param.thisObject.getFieldSilently("mTunerService")
                tryCreateQqsSlider()
                applySliderPlacement()
            }

        qqsPanelControllerClass
            .hookMethod("onInit")
            .runAfter { param ->
                qqsPanelController = param.thisObject
                tryCreateQqsSlider()
            }

        brightnessMirrorControllerClass
            .hookConstructor()
            .runAfter { param ->
                brightnessMirrorController = param.thisObject
                tryCreateQqsSlider()
            }

        qsPanelControllerBaseClass
            .hookMethod("setTiles")
            .runAfter { applySliderPlacement() }

        qsPanelClass
            .hookMethod("switchToParent")
            .runAfter { applySliderPlacement() }

        qsPanelClass
            .hookMethod("setBrightnessViewMargin")
            .runBefore { param ->
                val isQqsPanel =
                    qqsPanelController?.getFieldSilently("mView") === param.thisObject
                val moveToBottom = if (isQqsPanel) qqsSliderOnBottom else qsSliderOnBottom
                if (!moveToBottom) return@runBefore

                val slider = param.thisObject.getFieldSilently("mBrightnessView") as? View
                    ?: return@runBefore
                if (adjustSliderMargins(slider, true)) param.result = null
            }

        brightnessSliderControllerClass
            .hookMethod("onViewDetached")
            .runBefore { param ->
                if (isMovingSlider) param.result = null
            }

        brightnessSliderViewClass
            .hookMethod("dispatchTouchEvent")
            .runBefore { param ->
                if (param.thisObject === qqsBrightnessSliderView) {
                    try {
                        qqsBrightnessSliderController?.callMethod(
                            "mirrorTouchEvent",
                            param.args[0]
                        )
                    } catch (throwable: Throwable) {
                        log(this@BrightnessSlider, throwable)
                    }
                }
            }

        qqsPanelControllerClass
            .hookMethod("onViewAttached")
            .runBefore {
                if (!showQqsBrightnessSlider) return@runBefore

                try {
                    qqsBrightnessMirrorHandler?.callMethod("onQsPanelDettached")
                    qqsBrightnessController?.callMethod("unregisterCallbacks")
                } catch (throwable: Throwable) {
                    log(this@BrightnessSlider, throwable)
                }
            }
    }

    private fun tryCreateQqsSlider() {
        if (!showQqsBrightnessSlider ||
            qqsBrightnessSliderController != null ||
            brightnessControllerFactory == null ||
            brightnessSliderFactory == null ||
            brightnessMirrorController == null
        ) {
            return
        }

        val quickPanel = qqsPanelController
            ?.getFieldSilently("mView") as? ViewGroup ?: return
        val qsPanel = qsPanelController
            ?.getFieldSilently("mView") as? View ?: return

        quickPanel.post {
            try {
                val sliderController = brightnessSliderFactory.callMethod(
                    "create",
                    qsPanel.context,
                    quickPanel
                ) ?: run {
                    log(this@BrightnessSlider, "Unable to create the QQS brightness slider")
                    return@post
                }
                val sliderView = sliderController.getField("mView") as View
                val brightnessController =
                    createBrightnessController(sliderController) ?: run {
                        log(this@BrightnessSlider, "Unable to create the QQS brightness controller")
                        return@post
                    }

                val mirrorHandlerClass = findClass(
                    "$SYSTEMUI_PACKAGE.settings.brightness.BrightnessMirrorHandler",
                    suppressError = true
                ) ?: return@post
                val mirrorHandler = mirrorHandlerClass.constructors.first()
                    .newInstance(brightnessController)

                qqsBrightnessSliderController = sliderController
                qqsBrightnessSliderView = sliderView
                qqsBrightnessController = brightnessController
                qqsBrightnessMirrorHandler = mirrorHandler

                connectBrightnessMirror(mirrorHandler, brightnessController)
                try {
                    val tunerKeys: Any = arrayOf(QS_SHOW_BRIGHTNESS)
                    tunerService?.callMethod(
                        "addTunable",
                        quickPanel,
                        tunerKeys
                    )
                } catch (throwable: Throwable) {
                    log(this@BrightnessSlider, throwable)
                }
                registerBrightnessCallbacks(brightnessController)

                val initMethod = sliderController::class.java.findMethod("^init.*")
                    ?: throw NoSuchMethodException("BrightnessSliderController init method missing")
                initMethod.invoke(sliderController)

                val mirror = mirrorHandler.getFieldSilently("mirrorController")
                if (mirror != null) {
                    mirror.callMethod(
                        "addCallback",
                        mirrorHandler.getField("brightnessMirrorListener")
                    )
                }

                applySliderPlacement()
            } catch (throwable: Throwable) {
                log(this@BrightnessSlider, throwable)
            }
        }
    }

    private fun createBrightnessController(sliderController: Any): Any? {
        val factory = brightnessControllerFactory ?: return null
        val createdController = try {
            factory.callMethod("create", sliderController)
        } catch (_: Throwable) {
            null
        }
        if (createdController != null) return createdController

        val controllerClass = findClass(
            "$SYSTEMUI_PACKAGE.settings.brightness.BrightnessController",
            suppressError = true
        ) ?: return null
        val context = factory.getFieldSilently("mContext")
        val userTracker = factory.getFieldSilently("mUserTracker")
        val displayTracker = factory.getFieldSilently("mDisplayTracker")
        val mainExecutor = factory.getFieldSilently("mMainExecutor")
        val backgroundHandler = factory.getFieldSilently("mBackgroundHandler")
        val broadcastDispatcher = factory.getFieldSilently("mBroadcastDispatcher")
        val constructorArgs = listOf(
            arrayOf(context, sliderController, userTracker, displayTracker, mainExecutor, backgroundHandler),
            arrayOf(context, sliderController, userTracker, mainExecutor, backgroundHandler),
            arrayOf(context, sliderController, broadcastDispatcher, backgroundHandler)
        )

        for (args in constructorArgs) {
            for (constructor in controllerClass.constructors.filter { it.parameterCount == args.size }) {
                try {
                    return constructor.newInstance(*args)
                } catch (_: Throwable) {
                    // Try the constructor shape used by the next Android 14 QPR.
                }
            }
        }

        try {
            val icon = sliderController.callMethod("getIconView")
            return factory.callMethod("create", icon, sliderController)
        } catch (throwable: Throwable) {
            log(this, throwable)
        }
        return null
    }

    private fun connectBrightnessMirror(mirrorHandler: Any, brightnessController: Any) {
        val mirrorController = brightnessMirrorController ?: return
        val oldController = mirrorHandler.getFieldSilently("mirrorController")
        if (oldController != null) {
            oldController.callMethod(
                "removeCallback",
                mirrorHandler.getField("brightnessMirrorListener")
            )
        }

        mirrorHandler.setField("mirrorController", mirrorController)
        val mirrorListener = mirrorHandler.getField("brightnessMirrorListener")
        val mirrorListeners = mirrorController.getField("mBrightnessMirrorListeners")
        (mirrorListeners as? MutableSet<Any>)?.add(mirrorListener)

        val sliderController = brightnessController.getField("mControl")
        sliderController.setField("mMirrorController", mirrorController)
        val toggleSliderController = mirrorController.getField("mToggleSliderController")
        sliderController.setField("mMirror", toggleSliderController)
        if (toggleSliderController != null) {
            val mirrorSlider = toggleSliderController.getField("mView").getField("mSlider")
            toggleSliderController.callMethod("setMax", mirrorSlider.callMethod("getMax"))
            toggleSliderController.callMethod("setValue", mirrorSlider.callMethod("getProgress"))
        }
    }

    private fun registerBrightnessCallbacks(brightnessController: Any) {
        val handler = brightnessController.getField("mBackgroundHandler")
        handler.callMethod(
            "post",
            brightnessController.getField("mStartListeningRunnable")
        )
    }

    private fun applySliderPlacement() {
        val qsPanel = qsPanelController?.getFieldSilently("mView") as? ViewGroup
        val qsSlider = qsPanel?.getFieldSilently("mBrightnessView") as? View
        if (qsPanel != null && qsSlider != null && (qsSliderOnBottom || qsSliderWasMoved)) {
            placeBrightnessSlider(qsPanel, qsSlider, isQqs = false)
            qsSliderWasMoved = qsSliderOnBottom
        }

        val qqsPanel = qqsPanelController?.getFieldSilently("mView") as? ViewGroup
        val qqsSlider = qqsBrightnessSliderView
        if (qqsPanel != null && qqsSlider != null) {
            if (showQqsBrightnessSlider) {
                placeBrightnessSlider(qqsPanel, qqsSlider, isQqs = true)
            } else if (qqsSlider.parent === qqsPanel) {
                isMovingSlider = true
                qqsPanel.removeView(qqsSlider)
                isMovingSlider = false
            }
        }
    }

    private fun placeBrightnessSlider(panel: ViewGroup, slider: View, isQqs: Boolean) {
        isMovingSlider = true
        try {
            val currentSlider = panel.getFieldSilently("mBrightnessView") as? View
            if (currentSlider != null) {
                panel.removeView(currentSlider)
                adjustMovableContentStartIndex(panel, -1)
            }

            (slider.parent as? ViewGroup)?.removeView(slider)
            val moveToBottom = if (isQqs) qqsSliderOnBottom else qsSliderOnBottom
            val desiredIndex = if (moveToBottom) {
                if (isQqs) QQS_BRIGHTNESS_BOTTOM_INDEX else QS_BRIGHTNESS_BOTTOM_INDEX
            } else {
                0
            }
            panel.addView(slider, desiredIndex.coerceIn(0, panel.childCount))
            panel.setField("mBrightnessView", slider)
            adjustSliderMargins(slider, moveToBottom)
            adjustMovableContentStartIndex(panel, 1)
        } catch (throwable: Throwable) {
            log(this, throwable)
        } finally {
            isMovingSlider = false
        }
    }

    private fun adjustMovableContentStartIndex(panel: ViewGroup, offset: Int) {
        val currentIndex = panel.getFieldSilently("mMovableContentStartIndex") as? Int ?: return
        panel.setField("mMovableContentStartIndex", currentIndex + offset)
    }

    private fun adjustSliderMargins(slider: View, moveToBottom: Boolean): Boolean {
        val resources = mContext.resources
        val topId =
            resources.getIdentifier("qs_brightness_margin_top", "dimen", mContext.packageName)
        val bottomId =
            resources.getIdentifier("qs_brightness_margin_bottom", "dimen", mContext.packageName)
        if (topId == 0 || bottomId == 0) return false

        val offsetId =
            resources.getIdentifier("rounded_slider_boundary_offset", "dimen", mContext.packageName)
        val boundaryOffset = if (offsetId == 0) 0 else resources.getDimensionPixelSize(offsetId)
        val topMargin = resources.getDimensionPixelSize(topId) - boundaryOffset
        val bottomMargin = resources.getDimensionPixelSize(bottomId) - boundaryOffset
        val layoutParams = slider.layoutParams as? MarginLayoutParams ?: return false
        layoutParams.topMargin = if (moveToBottom) bottomMargin else topMargin
        layoutParams.bottomMargin = if (moveToBottom) topMargin else bottomMargin
        slider.layoutParams = layoutParams
        return true
    }

    companion object {
        private const val QS_SHOW_BRIGHTNESS = "qs_show_brightness"
        private const val QS_BRIGHTNESS_BOTTOM_INDEX = 1
        private const val QQS_BRIGHTNESS_BOTTOM_INDEX = 2
    }
}
