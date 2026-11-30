package br.pokebank.emu

import android.Manifest
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.Button
import androidx.compose.material.Card
import androidx.compose.material.Divider
import androidx.compose.material.MaterialTheme
import androidx.compose.material.OutlinedButton
import androidx.compose.material.Surface
import androidx.compose.material.Switch
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import br.pokebank.wfc.RootRedirect
import br.pokebank.wfc.WfcCrypto
import br.pokebank.wfc.WfcServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import me.magnum.melonds.ui.theme.MelonTheme

/** Tela do PokeBank dentro do emulador: servidor WFC proprio para Wi-Fi Club entre emulador e DS. */
class PokeBankActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MelonTheme {
                Surface(Modifier.fillMaxSize()) { PokeBankScreen() }
            }
        }
    }
}

@Composable
private fun PokeBankScreen() {
    val ctx = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var tick by remember { mutableIntStateOf(0) }
    var root by remember { mutableStateOf<Boolean?>(null) }
    var noSsl by remember { mutableStateOf(PokeBankPrefs.noSsl(ctx)) }
    var rootForDs by remember { mutableStateOf(PokeBankPrefs.rootForDs(ctx)) }
    LaunchedEffect(Unit) {
        root = withContext(Dispatchers.IO) { RootRedirect.hasRoot() }
        while (true) { delay(1000); tick++ }
    }
    val notifPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { PokeBankWfcService.start(ctx) }
    tick
    val running = PokeBankRuntime.running
    val srv = PokeBankRuntime.server
    val stats = remember(tick) { runCatching { PokeBankNative.readStats() }.getOrNull() }
    val ips = WfcServer.localIps()

    LazyColumn(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 12.dp)) {
        item {
            Text("PokeBank WFC", fontWeight = FontWeight.Bold, fontSize = 22.sp, modifier = Modifier.padding(top = 12.dp))
            Text(
                "Servidor Nintendo WFC proprio, dentro do emulador. Batalhas e trocas do Wi-Fi Club entre este emulador, " +
                    "outros emuladores e o Nintendo DS de verdade, sem internet.",
                fontSize = 13.sp,
            )
        }
        item {
            Card(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                Column(Modifier.padding(12.dp)) {
                    Text("Servidor: " + if (running) "ATIVO" else "parado", fontWeight = FontWeight.Bold,
                        color = if (running) MaterialTheme.colors.primary else MaterialTheme.colors.onSurface)
                    PokeBankRuntime.lastError?.let { Text(it, color = MaterialTheme.colors.error, fontSize = 12.sp) }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                        Button(onClick = {
                            if (Build.VERSION.SDK_INT >= 33) notifPerm.launch(Manifest.permission.POST_NOTIFICATIONS)
                            else PokeBankWfcService.start(ctx)
                        }, enabled = !running) { Text("Iniciar") }
                        OutlinedButton(onClick = { PokeBankWfcService.stop(ctx) }, enabled = running) { Text("Parar") }
                    }
                    stats?.let {
                        Text("Jogo emulado: ${it.dnsRedirected} DNS desviados, ${it.httpRewritten} pacotes HTTP, " +
                            "${it.stringsPatched} enderecos NoSSL", fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
                    }
                }
            }
        }
        item {
            Card(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                Column(Modifier.padding(12.dp)) {
                    SwitchRow("Patch NoSSL automatico (na memoria do jogo)", noSsl) {
                        noSsl = it; PokeBankPrefs.setNoSsl(ctx, it); PokeBankPrefs.applyNative(ctx)
                    }
                    Text("Necessario para o login do WFC. Nao altera o arquivo da ROM.", fontSize = 12.sp)
                    Divider(Modifier.padding(vertical = 8.dp))
                    SwitchRow("Liberar para o DS de verdade (root)", rootForDs) {
                        rootForDs = it; PokeBankPrefs.setRootForDs(ctx, it)
                        Toast.makeText(ctx, "Vale na proxima vez que iniciar o servidor", Toast.LENGTH_SHORT).show()
                    }
                    Text("Root: " + when (root) { null -> "verificando..."; true -> "disponivel"; false -> "nao encontrado" } +
                        if (running && rootForDs) (if (PokeBankRuntime.redirectActive) " - portas 53/80 ativas" else " - portas NAO ativas") else "",
                        fontSize = 12.sp)
                }
            }
        }
        item {
            Card(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                Column(Modifier.padding(12.dp)) {
                    Text("Como usar", fontWeight = FontWeight.Bold)
                    Text(
                        "No emulador: inicie o servidor e jogue. Nada a configurar no jogo (use \"DNS automatico\").\n\n" +
                            "No DS de verdade (precisa de root e da ROM com patch NoSSL): ligue o roteador do celular SEM senha; " +
                            "no jogo, Nintendo WFC Settings > DNS automatico NAO > Primario e Secundario = um destes IPs:",
                        fontSize = 12.sp,
                    )
                    ips.forEach { ip ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(ip, fontFamily = FontFamily.Monospace, fontSize = 16.sp, modifier = Modifier.weight(1f))
                            OutlinedButton(onClick = { clipboard.setText(AnnotatedString(ip)) }) { Text("Copiar") }
                        }
                    }
                }
            }
        }
        item {
            Text("Online agora", fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 8.dp))
            val online = srv?.online() ?: emptyList()
            if (online.isEmpty()) Text("Ninguem conectado.", fontSize = 12.sp)
            online.forEach { p -> Text("${p.name.ifBlank { "?" }} - ${p.game} - ${p.friendCode} - ${p.status} (${p.ip})", fontSize = 13.sp) }
            val open = srv?.matches?.all() ?: emptyList()
            Text("Partidas abertas (Wi-Fi Club): ${open.size}", fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 8.dp))
            open.forEach { h -> Text("${h.fields["ingamesn"] ?: "?"} - ${h.gameId} - pid ${h.fields["dwc_pid"] ?: "?"}", fontSize = 13.sp) }
            Text("Codigos de amigo (para o Pal Pad)", fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 8.dp))
            val profiles = srv?.db?.profiles() ?: emptyList()
            if (profiles.isEmpty()) Text("Nenhum ainda. Conecte cada jogo uma vez.", fontSize = 12.sp)
            profiles.forEach { p ->
                Text("${p.ingamesn.ifBlank { p.devname }} (${p.gsbrcd.take(4)}): " +
                    WfcCrypto.formatFriendCode(WfcCrypto.friendCode(p.profileId, p.gsbrcd.take(4))),
                    fontFamily = FontFamily.Monospace, fontSize = 13.sp)
            }
            Divider(Modifier.padding(vertical = 8.dp))
            Text("Registro", fontWeight = FontWeight.Bold)
        }
        items(PokeBankRuntime.log.take(200)) { Text(it, fontFamily = FontFamily.Monospace, fontSize = 11.sp) }
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Text(label, Modifier.weight(1f), fontSize = 14.sp)
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
