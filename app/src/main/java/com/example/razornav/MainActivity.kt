package com.example.razornav

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import com.example.razornav.phone.PhoneNavigationActivity

/** Phone entry point. It opens the real phone navigation screen. */
class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        startActivity(Intent(this, PhoneNavigationActivity::class.java))
        finish()
    }
}
