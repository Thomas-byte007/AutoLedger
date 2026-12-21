package com.local.autoledger

import android.content.Context
import android.os.Parcelable
import android.provider.Settings
import android.util.SparseArray
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.test.core.app.ApplicationProvider
import com.google.android.material.materialswitch.MaterialSwitch
import com.local.autoledger.capture.PaymentAccessibilityService
import com.local.autoledger.data.Prefs
import com.local.autoledger.ui.SettingsFragment
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SettingsSwitchStateTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        Prefs.captureEnabled = true
        Prefs.keepAlive = false
        Prefs.accessEnabled = true
    }

    @Test
    fun 恢复旧页面开关状态不会覆盖三个独立的记账偏好() {
        grantAccessibility(true)
        val root = settingsView()

        // 旧版本的三个开关共用 switchView，系统 Bundle 里只有最后一个值。
        val savedState = SparseArray<Parcelable>()
        val oldSwitch = MaterialSwitch(root.context).apply {
            id = R.id.switchView
            isChecked = false
        }
        oldSwitch.saveHierarchyState(savedState)
        assertNotNull(savedState[R.id.switchView])

        root.restoreHierarchyState(savedState)
        assertTrue(Prefs.captureEnabled)
        assertFalse(Prefs.keepAlive)
        assertTrue(Prefs.accessEnabled)
        assertTrue(switch(root, R.id.rowCapture).isChecked)
        assertFalse(switch(root, R.id.rowKeepAlive).isChecked)
        assertTrue(switch(root, R.id.rowAccess).isChecked)

        // 用户主动关闭仍然需要正确写回。
        switch(root, R.id.rowCapture).performClick()
        switch(root, R.id.rowAccess).performClick()
        assertFalse(Prefs.captureEnabled)
        assertFalse(Prefs.accessEnabled)
    }

    @Test
    fun 系统授权暂时不可用不会关掉已启用的功能开关() {
        grantAccessibility(false)
        val root = settingsView()
        assertTrue(switch(root, R.id.rowCapture).isChecked)
        assertTrue(switch(root, R.id.rowAccess).isChecked)
        assertTrue(Prefs.captureEnabled)
        assertTrue(Prefs.accessEnabled)
    }

    private fun settingsView(): View {
        val activity = Robolectric.buildActivity(AppCompatActivity::class.java).setup().get()
        val fragment = SettingsFragment()
        activity.supportFragmentManager.beginTransaction()
            .add(android.R.id.content, fragment)
            .commitNow()
        return fragment.requireView()
    }

    private fun switch(root: View, rowId: Int): MaterialSwitch =
        root.findViewById<View>(rowId).findViewById(R.id.switchView)

    private fun grantAccessibility(granted: Boolean) {
        val service = if (granted) {
            "${context.packageName}/${PaymentAccessibilityService::class.java.name}"
        } else ""
        Settings.Secure.putString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, service)
    }
}
