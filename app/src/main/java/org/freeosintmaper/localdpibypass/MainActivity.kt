package org.freeosintmaper.localdpibypass

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import org.freeosintmaper.localdpibypass.diagnostics.DiagnosticReport
import org.freeosintmaper.localdpibypass.diagnostics.NetworkDiagnostics
import org.freeosintmaper.localdpibypass.ui.LocalDpiTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            LocalDpiTheme {
                DashboardScreen()
            }
        }
    }
}

@Composable
private fun DashboardScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var isChecking by remember { mutableStateOf(false) }
    var report by remember { mutableStateOf<DiagnosticReport?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "LOCAL DPI BYPASS",
                    color = MaterialTheme.colorScheme.primary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 2.sp
                )
                Text(
                    text = "Состояние сети",
                    style = MaterialTheme.typography.headlineLarge,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "Локальная диагностика Android без root и удалённого VPN-сервера.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium
                )
            }

            StatusCard()

            Button(
                onClick = {
                    if (!isChecking) {
                        isChecking = true
                        errorMessage = null
                        scope.launch {
                            try {
                                report = NetworkDiagnostics.run(context)
                            } catch (error: Exception) {
                                report = null
                                errorMessage = error.message ?: error.javaClass.simpleName
                            } finally {
                                isChecking = false
                            }
                        }
                    }
                },
                enabled = !isChecking,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp),
                shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary
                )
            ) {
                if (isChecking) {
                    CircularProgressIndicator(
                        modifier = Modifier.height(20.dp),
                        color = MaterialTheme.colorScheme.onPrimary,
                        strokeWidth = 2.dp
                    )
                } else {
                    Text("Проверить соединение", fontWeight = FontWeight.Bold)
                }
            }

            errorMessage?.let { message ->
                InfoCard(title = "Ошибка диагностики") {
                    Text(
                        text = message,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }

            report?.let {
                DiagnosticResults(report = it)
            }

            InfoCard(title = "Что проверяется") {
                BulletLine("Активный тип подключения: Wi-Fi или мобильная сеть.")
                BulletLine("DNS: получение IPv4- и IPv6-адресов для example.com.")
                BulletLine("HTTPS/TLS: обычное защищённое соединение с example.com.")
            }

            Text(
                text = "Проверка выполняется только после нажатия кнопки. Результаты остаются на устройстве. Диагностический запрос обращается к example.com.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall
            )

            Text(
                text = "ПРОТОТИП 0.1.0 · VPN/TUN И ПЕРЕХВАТ ТРАФИКА НЕ ВКЛЮЧЕНЫ",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 10.sp,
                letterSpacing = 0.8.sp
            )
        }
    }
}

@Composable
private fun StatusCard() {
    InfoCard(title = "Состояние движка") {
        Surface(
            color = Color(0xFF59451D),
            shape = RoundedCornerShape(50)
        ) {
            Text(
                text = "В разработке",
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                color = Color(0xFFFFD98A),
                fontWeight = FontWeight.SemiBold,
                fontSize = 12.sp
            )
        }
        Text(
            text = "Сейчас приложение выполняет только сетевые проверки. Оно не меняет маршрутизацию и не влияет на другие приложения.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium
        )
    }
}

@Composable
private fun DiagnosticResults(report: DiagnosticReport) {
    InfoCard(title = "Результаты проверки") {
        ResultRow("Подключение", report.networkName)
        ResultRow("DNS", report.dnsStatus)
        ResultRow("Время DNS", report.dnsElapsedMs?.let { it.toString() + " мс" } ?: "—")
        ResultRow(
            "IPv4",
            report.ipv4Addresses.takeIf { it.isNotEmpty() }?.joinToString() ?: "Адреса не получены"
        )
        ResultRow(
            "IPv6",
            report.ipv6Addresses.takeIf { it.isNotEmpty() }?.joinToString() ?: "Адреса не получены"
        )
        ResultRow("HTTPS/TLS", report.httpsStatus)
        ResultRow("Время HTTPS", report.httpsElapsedMs?.let { it.toString() + " мс" } ?: "—")
        Text(
            text = "Это диагностический тест одного адреса, а не заключение о наличии или отсутствии фильтрации у провайдера.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall
        )
    }
}

@Composable
private fun InfoCard(
    title: String,
    content: @Composable () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        )
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            content()
        }
    }
}

@Composable
private fun ResultRow(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(
            text = label,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.labelMedium
        )
        Text(
            text = value,
            color = MaterialTheme.colorScheme.onSurface,
            style = MaterialTheme.typography.bodyMedium
        )
    }
}

@Composable
private fun BulletLine(text: String) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.Top
    ) {
        Text("•", color = MaterialTheme.colorScheme.primary)
        Text(
            text = text,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium
        )
    }
}
