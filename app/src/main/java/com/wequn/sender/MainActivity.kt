package com.wequn.sender

import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Campaign
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.wequn.sender.ui.MainViewModel
import com.wequn.sender.ui.screens.GroupsScreen
import com.wequn.sender.ui.screens.SendScreen
import com.wequn.sender.ui.screens.TemplatesScreen
import com.wequn.sender.ui.theme.WeChatGreen
import com.wequn.sender.ui.theme.WeQunTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            WeQunTheme {
                WeQunRootApp()
            }
        }
    }
}

private enum class MainTab(val label: String, val icon: ImageVector) {
    TEMPLATES("广告模板", Icons.Default.Campaign),
    GROUPS("目标群聊", Icons.Default.Groups),
    SEND("开始群发", Icons.AutoMirrored.Filled.Send)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WeQunRootApp(viewModel: MainViewModel = viewModel()) {
    var selectedTabIndex by rememberSaveable { mutableIntStateOf(0) }

    val persistedState by viewModel.persistedState.collectAsState()
    val runState by viewModel.taskRunState.collectAsState()
    val permissions by viewModel.permissions.collectAsState()
    val toastMessage by viewModel.toastMessage.collectAsState()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    // Refresh permissions whenever user returns from System Settings
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshPermissions()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(toastMessage) {
        toastMessage?.let { msg ->
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            viewModel.clearToast()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "微群助手",
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = WeChatGreen
                )
            )
        },
        bottomBar = {
            NavigationBar {
                MainTab.entries.forEachIndexed { index, tab ->
                    NavigationBarItem(
                        selected = selectedTabIndex == index,
                        onClick = { selectedTabIndex = index },
                        icon = { Icon(tab.icon, contentDescription = tab.label) },
                        label = { Text(tab.label) }
                    )
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            when (MainTab.entries[selectedTabIndex]) {
                MainTab.TEMPLATES -> TemplatesScreen(
                    state = persistedState,
                    viewModel = viewModel
                )

                MainTab.GROUPS -> GroupsScreen(
                    state = persistedState,
                    viewModel = viewModel
                )

                MainTab.SEND -> SendScreen(
                    state = persistedState,
                    runState = runState,
                    permissions = permissions,
                    viewModel = viewModel
                )
            }
        }
    }
}
