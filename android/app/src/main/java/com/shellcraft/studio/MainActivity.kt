package com.shellcraft.studio

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import com.shellcraft.studio.ui.MainScreen
import com.shellcraft.studio.ui.ShellcraftTheme

class MainActivity : ComponentActivity() {
    private val editor: Editor by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))
        super.onCreate(savedInstanceState)
        setContent { ShellcraftTheme { MainScreen(editor) } }
    }

    override fun onStop() {
        super.onStop()
        editor.commit() // a number still being typed counts too, should Android close the app
    }
}
