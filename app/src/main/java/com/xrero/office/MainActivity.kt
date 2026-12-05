package com.xrero.office

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.xrero.office.design.XreroTheme
import com.xrero.office.home.HomePlaceholder

/** M0: the app shell only. The account wall (M2) and the real Home (M3) replace the placeholder. */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge() // edge-to-edge cannot be turned off on API 36 (plan section 2.3)
        super.onCreate(savedInstanceState)
        setContent {
            XreroTheme {
                HomePlaceholder()
            }
        }
    }
}
