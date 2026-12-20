package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.example.core.configureAppCheck
import com.example.ui.FoliantAppRoot
import com.google.firebase.FirebaseApp

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Configure Firebase App Check with launch intent before UI, ViewModels, or Firebase calls.
        // Skipped when the build has no google-services.json (local offline mode).
        if (FirebaseApp.getApps(this).isNotEmpty()) {
            configureAppCheck(this, intent)
        }

        enableEdgeToEdge()
        setContent {
            FoliantAppRoot()
        }
    }
}
