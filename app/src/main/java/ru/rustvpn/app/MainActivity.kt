package ru.rustvpn.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.weight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Security
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import ru.rustvpn.app.data.ProfileStore
import ru.rustvpn.app.data.ServerProfile

private val Background = Color(0xFF0B1020)
private val Panel = Color(0xFF151D31)
private val Accent = Color(0xFF65D6AD)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { RustVpnScreen() }
    }
}

@Composable
private fun RustVpnScreen() {
    val context = androidx.compose.ui.platform.LocalContext.current
    var profiles by remember { mutableStateOf(ProfileStore.load(context)) }
    var showImport by remember { mutableStateOf(false) }
    var importText by remember { mutableStateOf("") }
    var importError by remember { mutableStateOf<String?>(null) }

    MaterialTheme {
        Surface(modifier = Modifier.fillMaxSize(), color = Background) {
            Column(
                modifier = Modifier.fillMaxSize().padding(22.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Security, contentDescription = null, tint = Accent)
                    Text("RUST VPN", modifier = Modifier.padding(start = 10.dp), color = Color.White,
                        style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.weight(1f))
                    Text("v0.2.0", color = Color.LightGray)
                }
                Spacer(Modifier.height(30.dp))
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(24.dp),
                    colors = CardDefaults.cardColors(containerColor = Panel)
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text("VPN отключён", color = Color.White, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(20.dp))
                        Surface(shape = CircleShape, color = Color(0xFF26334B)) {
                            Icon(Icons.Default.Security, contentDescription = "Статус VPN",
                                modifier = Modifier.padding(28.dp), tint = Accent)
                        }
                        Spacer(Modifier.height(16.dp))
                        Text("Сетевое ядро подключается на следующем этапе",
                            color = Color(0xFFADB8CC), style = MaterialTheme.typography.bodyMedium)
                        Spacer(Modifier.height(18.dp))
                        Button(onClick = {}, enabled = false, modifier = Modifier.fillMaxWidth()) {
                            Text("Подключиться")
                        }
                    }
                }
                Spacer(Modifier.height(20.dp))
                Card(
                    modifier = Modifier.fillMaxWidth().weight(1f, fill = false),
                    colors = CardDefaults.cardColors(containerColor = Panel),
                    shape = RoundedCornerShape(18.dp)
                ) {
                    Column(Modifier.fillMaxWidth().padding(18.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Мои серверы", color = Color.White, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.weight(1f))
                            Text("${profiles.size}", color = Accent)
                        }
                        Spacer(Modifier.height(8.dp))
                        if (profiles.isEmpty()) {
                            Text("Пока нет импортированных серверов", color = Color(0xFFADB8CC))
                        } else {
                            LazyColumn(modifier = Modifier.height(180.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(profiles, key = { it.id }) { profile ->
                                    ProfileRow(profile)
                                }
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                        OutlinedButton(onClick = { showImport = true }, modifier = Modifier.fillMaxWidth()) {
                            Icon(Icons.Default.Add, contentDescription = null)
                            Text("  Добавить ссылку или подписку")
                        }
                    }
                }
                Spacer(Modifier.height(14.dp))
                Text("Импортированные конфигурации сохраняются на устройстве. Подключение появится после интеграции ядра.",
                    color = Color(0xFF7F8BA3), style = MaterialTheme.typography.bodySmall)
            }
        }
    }

    if (showImport) {
        AlertDialog(
            onDismissRequest = { showImport = false },
            title = { Text("Импорт серверов") },
            text = {
                Column {
                    Text("Вставь одну ссылку или текст подписки. Поддерживаются VLESS, VMess, Trojan, Shadowsocks, Hysteria 2, TUIC и WireGuard.")
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = importText,
                        onValueChange = { importText = it; importError = null },
                        modifier = Modifier.fillMaxWidth(),
                        minLines = 4,
                        placeholder = { Text("vless://… или ссылка подписки") }
                    )
                    importError?.let {
                        Spacer(Modifier.height(8.dp))
                        Text(it, color = MaterialTheme.colorScheme.error)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    try {
                        profiles = ProfileStore.add(context, importText)
                        importText = ""
                        importError = null
                        showImport = false
                    } catch (error: Exception) {
                        importError = error.message ?: "Не удалось импортировать конфигурацию"
                    }
                }) { Text("Импортировать") }
            },
            dismissButton = { TextButton(onClick = { showImport = false }) { Text("Отмена") } }
        )
    }
}

@Composable
private fun ProfileRow(profile: ServerProfile) {
    Column(
        modifier = Modifier.fillMaxWidth().background(Color(0xFF202B42), RoundedCornerShape(12.dp)).padding(12.dp)
    ) {
        Text(profile.name, color = Color.White, fontWeight = FontWeight.Medium)
        Spacer(Modifier.height(3.dp))
        Text("${profile.protocol} • ${profile.server}", color = Color(0xFFADB8CC),
            style = MaterialTheme.typography.bodySmall)
    }
}
