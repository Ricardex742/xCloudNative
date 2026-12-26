package com.xcloud.tclnative.ui.dashboard

import android.app.Activity
import android.view.Window
import com.xcloud.tclnative.ui.ImmersiveWindow
import com.xcloud.tclnative.webrtc.AndroidTriggerInput
import java.lang.ref.WeakReference

/** Only windows owned by this Activity. Never inject into Android or another application. */
internal object AppControllerWindows {
    private data class Entry(val activity: WeakReference<Activity>,val window: WeakReference<Window>,val followsPlaybackDisplay: Boolean)
    private val entries=mutableListOf<Entry>()
    private val usb=java.util.WeakHashMap<Activity,WeakReference<com.xcloud.tclnative.webrtc.UsbDirectController>>()
    private val triggerInputs = java.util.WeakHashMap<Activity,AndroidTriggerInput>()
    fun triggers(activity: Activity) = triggerInputs.getOrPut(activity) { AndroidTriggerInput(activity) }
    fun usb(activity: Activity,value: com.xcloud.tclnative.webrtc.UsbDirectController) { usb[activity]=WeakReference(value) }
    fun directPad(activity: Activity?) = activity?.let { usb[it]?.get() }?.takeIf { it.source != null }
    fun usbActive(activity: Activity?)=activity?.let { usb[it]?.get()?.source!=null }==true
    fun suppressed(activity: Activity?,deviceId: Int)=activity?.let { usb[it]?.get()?.ownsAndroid(deviceId) }==true
    fun attach(activity: Activity,window: Window,followsPlaybackDisplay: Boolean = false) {
        detach(window)
        entries += Entry(WeakReference(activity),WeakReference(window),followsPlaybackDisplay)
        if (followsPlaybackDisplay) ImmersiveWindow.syncPlaybackDisplay(window, activity.window)
    }
    fun refreshPlaybackDisplay(activity: Activity) {
        entries.filter { it.followsPlaybackDisplay && it.activity.get() === activity }.forEach { entry ->
            entry.window.get()?.let { ImmersiveWindow.syncPlaybackDisplay(it, activity.window) }
        }
    }
    fun detach(window: Window) { entries.removeAll { it.window.get()==null || it.window.get()===window } }
    fun clear(activity: Activity) {
        entries.removeAll { it.activity.get()==null || it.activity.get()===activity }
        usb.remove(activity)
        triggerInputs.remove(activity)
    }
    fun current(activity: Activity): Window? {
        entries.removeAll { it.window.get()==null || it.activity.get()==null }
        return entries.asReversed().firstOrNull { it.activity.get()===activity && it.window.get()?.decorView?.hasWindowFocus()==true }
            ?.window?.get() ?: activity.window.takeIf { it.decorView.hasWindowFocus() }
    }
}
