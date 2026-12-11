package com.osmaicoach.collector

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Locale

/** Ajustes → Dados: banco de prints de referência (1.3). Guardar print, corrigir valores certos, testar leitura com % de acerto por tela e campo. */
@Composable
internal fun RefBankBlock() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val bus = UiBus.version
    var refs by remember(bus) { mutableStateOf(RefBank.list(ctx)) }
    var armed by remember { mutableStateOf(RefBank.armed.get()) }
    var editing by remember { mutableStateOf<RefBank.Ref?>(null) }
    var result by remember { mutableStateOf(RefBank.lastRun(ctx)?.let { RefBank.summaryText(it, null) } ?: "") }
    var busy by remember { mutableStateOf(false) }
    val fmt = remember { SimpleDateFormat("dd/MM HH:mm", Locale.getDefault()) }
    Title("Banco de prints de referência (acerto do OCR)")
    Hint("Mais fácil: toque na bolha do OSM e em \"📌 Print\" (guarda a tela que está aberta, qualquer uma). Ou guarde prints de Classificação, painel de Tática e Resultado, confirme os valores certos uma vez e use \"Testar leitura\": o app relê todos com o OCR atual e mostra o % de acerto por tela e por campo (e a diferença para o último teste). Os prints ficam só no aparelho.", "como usar")
    OutlinedButton(
        onClick = { armed = !armed; RefBank.armed.set(armed); if (armed) Toast.makeText(ctx, "Abra no OSM a Classificação, o painel de Tática ou o Resultado: o próximo print com números será guardado.", Toast.LENGTH_LONG).show() },
        modifier = Modifier.fillMaxWidth().padding(top = 6.dp)
    ) { Text(if (armed) "⏳ Esperando uma tela do OSM… (toque para cancelar)" else "📌 Guardar print de referência") }
    Text("${refs.size} print(s) guardado(s) • ${refs.count { it.truth != null }} com valores confirmados", fontSize = 12.sp, color = C.MUTED, modifier = Modifier.padding(top = 4.dp))
    for (r in refs) {
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Column(Modifier.weight(1f)) {
                Text("${RefBank.label(r.type)} • ${fmt.format(java.util.Date(r.at))}", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                Text("${r.read.size} campo(s) lidos • " + (r.truth?.let { "confirmado (${it.size})" } ?: "falta confirmar"), fontSize = 11.5.sp, color = if (r.truth != null) C.OK else C.WARN)
            }
            TextButton(onClick = { editing = r }) { Text("Corrigir") }
            TextButton(onClick = { RefBank.delete(ctx, r.id); refs = RefBank.list(ctx) }) { Text("Excluir") }
        }
    }
    OutlinedButton(
        onClick = {
            busy = true
            scope.launch {
                val (run, prev) = withContext(Dispatchers.IO) { runCatching { RefBank.test(ctx) }.getOrNull() } ?: run { busy = false; result = "Não consegui testar agora."; return@launch }
                result = if (run.total == 0) "Nenhum print com valores confirmados: corrija pelo menos um." else RefBank.summaryText(run, prev)
                busy = false
            }
        },
        enabled = !busy && refs.any { it.truth != null }, modifier = Modifier.fillMaxWidth().padding(top = 6.dp)
    ) { Text(if (busy) "Lendo…" else "🧪 Testar leitura") }
    if (result.isNotBlank()) Text(result, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))

    editing?.let { r ->
        val fields = remember(r.id) { mutableStateMapOf<String, String>().apply { putAll(r.read); r.truth?.let { putAll(it) } } }
        var newKey by remember(r.id) { mutableStateOf("") }
        var newVal by remember(r.id) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text("Valores certos (${RefBank.label(r.type)})", fontSize = 16.sp) },
            text = {
                Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                    val th = remember(r.id) { RefBank.thumb(ctx, r.id) }
                    var big by remember(r.id) { mutableStateOf(false) }
                    if (th != null) {
                        TextButton(onClick = { big = !big }) { Text(if (big) "🔍 Voltar ao tamanho da tela" else "🔍 Ampliar o print (arraste para os lados)", fontSize = 12.sp) }
                        if (big) androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) { androidx.compose.foundation.Image(th.asImageBitmap(), "print guardado", Modifier.width(1500.dp)) }
                        else androidx.compose.foundation.Image(th.asImageBitmap(), "print guardado", Modifier.fillMaxWidth().padding(bottom = 6.dp))
                    }
                    Text("O app entendeu esta tela como: ${RefBank.label(r.type)}. Se não é, toque no tipo certo (os valores são lidos de novo):", fontSize = 12.sp)
                    Row(Modifier.fillMaxWidth()) {
                        for (k in RefBank.KINDS) TextButton(onClick = { scope.launch { val ok = withContext(Dispatchers.IO) { RefBank.retype(ctx, r.id, k) }; refs = RefBank.list(ctx); editing = null; if (ok) Toast.makeText(ctx, "Tipo trocado: ${RefBank.label(k)}. Abra Corrigir de novo.", Toast.LENGTH_LONG).show() } }, enabled = k != r.type) { Text(RefBank.label(k).substringBefore(' '), fontSize = 11.sp) }
                    }
                    if (fields.isEmpty()) Text("Nenhum campo foi lido neste print. Adicione abaixo os que quer conferir (ex.: p03.pts = 21).", fontSize = 12.sp, color = C.WARN)
                    Text("Corrija o que o OCR leu errado; o que estiver certo, deixe. Para um campo que o OCR não leu, adicione abaixo (ex.: p03.pts = 21).", fontSize = 12.sp, color = C.MUTED)
                    for (k in fields.keys.sorted()) OutlinedTextField(fields[k] ?: "", { fields[k] = it }, label = { Text(k, fontSize = 11.sp) }, singleLine = true, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
                    OutlinedTextField(newKey, { newKey = it }, label = { Text("campo novo (ex.: p03.pts)", fontSize = 11.sp) }, singleLine = true, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
                    OutlinedTextField(newVal, { newVal = it }, label = { Text("valor certo", fontSize = 11.sp) }, singleLine = true, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val all = HashMap<String, String>(fields)
                    if (newKey.isNotBlank() && newVal.isNotBlank()) all[newKey.trim().lowercase()] = newVal.trim()
                    RefBank.saveTruth(ctx, r.id, all); refs = RefBank.list(ctx); editing = null
                }) { Text("Confirmar") }
            },
            dismissButton = { TextButton(onClick = { editing = null }) { Text("Cancelar") } }
        )
    }
}

/** Ajustes → Dados: IA com imagem como juiz do que não fecha (1.5): liga/desliga e teto de chamadas por dia. */
@Composable
internal fun AiJudgeBlock() {
    val ctx = LocalContext.current
    var on by remember { mutableStateOf(AiJudge.enabled(ctx)) }
    var cap by remember { mutableStateOf(AiJudge.cap(ctx).toString()) }
    Title("IA como juiz da leitura")
    Hint("Quando uma linha da Classificação, o placar ou o painel de Tática não fecha a conta nem depois de reler ampliado, o app manda SÓ esse recorte para a IA com imagem que você já configurou. A resposta só vale se passar nas mesmas contas do leitor e não contradisser o que já foi lido; senão é descartada. Usa a cota da sua chave de IA (só nos casos que falham), com teto por dia.", "como funciona")
    SwitchRow("Usar a IA só como juiz", on) { on = it; Settings.put(ctx, AiJudge.ON, if (it) "1" else "0") }
    OutlinedTextField(cap, { v -> cap = v.filter { it.isDigit() }.take(3); Settings.put(ctx, AiJudge.CAP, cap.ifBlank { "0" }) }, label = { Text("Máximo de chamadas por dia") }, singleLine = true, modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
    Text("Hoje: ${AiJudge.usedToday(ctx)} chamada(s) • correções feitas pela IA desde que o app abriu: ${AiJudge.fixes.get()}", fontSize = 12.sp, color = C.MUTED, modifier = Modifier.padding(top = 4.dp))
}

/** Ajustes → Dados: leitura pela acessibilidade do OSM (texto exato) em vez do OCR. */
@Composable
internal fun A11yReadBlock() {
    val ctx = LocalContext.current
    var on by remember { mutableStateOf(A11yReader.mode(ctx) == "use") }
    Title("Leitura pela acessibilidade")
    Hint("O OSM entrega o texto exato de cada campo pela acessibilidade (sem trocar 5 por E, sem ler imagem de fundo, banner ou mensagem de outro app). Desligado: o app só COMPARA com o OCR e escreve no log o que divergiu. Ligado: usa o texto da acessibilidade quando a tela o entrega; senão volta ao OCR. Foto-sondas (cores, bolinhas) continuam pela imagem.")
    SwitchRow("Usar o texto da acessibilidade no lugar do OCR", on) { on = it; Settings.put(ctx, A11yReader.MODE, if (it) "use" else "log") }
}
