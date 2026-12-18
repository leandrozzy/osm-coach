package com.osmaicoach.collector

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONArray
import org.json.JSONObject

/**
 * Cartões de STATUS sempre visíveis (91ª rodada): as melhorias 2.3, 3.1 e 3.3 só apareciam quando havia dado suficiente e, quando não apareciam,
 * o usuário não sabia por quê. Aqui cada uma diz o que já tem e o que falta. Texto puro (funções testáveis) + Composables finos.
 */
object StatusText {
    private fun m(x: Double) = Playbook.money(x)

    /** Revenda (3.1) e treino que valoriza (3.3) do slot: o que já foi lido e o que falta para sair uma sugestão. */
    suspend fun resale(repo: Repo, slot: Int): List<String> {
        val out = ArrayList<String>()
        val mine = repo.playersOf(slot).filter { it.owner == "MY" }
        val withVal = mine.count { Money.parse(it.valueText)?.let { v -> v > 0.0 } == true && it.strength != null && it.age != null }
        val model = Resale.fitValue(mine)
        out.add(if (model != null) "✅ Valor estimado do elenco: calculado com $withVal jogadores (erro típico ~${(model.err * 100).toInt()}%)."
        else "⏳ Valor do elenco: $withVal jogador(es) com valor, força e idade lidos (precisa de 8). Leia o Plantel do seu time até o fim.")
        val listings = repo.dao.listingsOf(slot)
        out.add(if (listings.isEmpty()) "⏳ Mercado: nenhum jogador lido. Abra o Mercado e role a lista."
        else "✅ Mercado lido: ${listings.size} jogador(es), ${listings.count { it.strength != null && it.age != null }} com força e idade.")
        val ledger = Ledger.parse(repo.dao.plan(slot, "ledger")?.json)
        val hist = repo.dao.plan(slot, "phist")?.json?.let { runCatching { JSONObject(it) }.getOrNull() } ?: JSONObject()
        val paid = SellPrices.learnedRatio(ledger, hist)
        out.add(if (paid != null) "✅ Quanto a CPU paga: ${"%.2f".format(paid.first).replace('.', ',')}× o valor (aprendido em ${paid.second} vendas suas)."
        else "ℹ Quanto a CPU paga: usando o teto da liga (faltam vendas suas lidas em Negociações).")
        if (model != null && listings.isNotEmpty()) {
            val ps = Resale.picks(listings, mine.map { it.nameKey }.toSet(), model, paid?.first ?: Playbook.MAX_PRICE, Money.parse(repo.fieldMap(slot)[K.CASH]?.value))
            out.add(if (ps.isEmpty()) "➖ Nenhum jogador do Mercado está abaixo do preço-alvo agora (nada para comprar e revender)."
            else "🔁 ${ps.size} abaixo do preço-alvo: " + ps.take(3).joinToString("; ") { "${it.name} pede ${m(it.price)} (lucro ~${m(it.profit)})" })
        }
        val st = Resale.stats(repo.dao.plan(slot, "resale")?.json)
        out.add(if (st.n == 0 && st.open == 0) "📈 Revendas feitas: ainda nenhuma registrada." else "📈 Revendas: ${st.n} concluída(s), lucro real ${m(st.profit)}" + (if (st.open > 0) ", ${st.open} à espera de venda" else ""))
        return out
    }

    suspend fun trainValue(repo: Repo): List<String> {
        val rates = Hints.valueRates(repo)
        if (rates.isEmpty()) return listOf("⏳ Treino que valoriza: ainda sem medições. O app mede a cada leitura do Plantel com o jogador treinando (precisa de ~1 dia de treino por faixa de idade).")
        return listOf("✅ Treino que valoriza (M por dia de treino): " + rates.entries.sortedBy { it.key }.joinToString("; ") { "${it.key}: ${"%.2f".format(it.value.first).replace('.', ',')}M (${it.value.second} medições)" },
            "A dica aparece no treinador só quando nenhum titular da posição precisa do treino.")
    }

    /** Teste controlado entre duas táticas (2.3): o que já foi testado e por que pode não haver teste agora. */
    fun expTest(json: String?): List<String> {
        val a = json?.let { runCatching { JSONArray(it) }.getOrNull() } ?: JSONArray()
        val out = ArrayList<String>()
        if (a.length() == 0) out.add("Nenhum teste feito ainda. O app só testa quando: o rival é HUMANO, o jogo não é de Copa/Batalha, a diferença entre as duas melhores táticas é ≤ ${Director.EXPLORE_GAP} pts esperados e nenhuma está na lista EVITE. Ao gerar a tática nessas condições, aparece \"🧪 Teste entre A e B\" nas notas da tática.")
        else for (i in a.length() - 1 downTo maxOf(0, a.length() - 6)) a.optJSONObject(i)?.let { o ->
            out.add("J${o.optInt("round")} vs ${o.optString("rival")}: ${o.optString("a")} (${o.optInt("usedA")}× jogada) × ${o.optString("b")} (${o.optInt("usedB")}× jogada) — diferença ${o.optDouble("gap")} pts; sugerida: ${o.optString("b")}")
        }
        return out
    }

    fun a11y(json: String?): List<String> {
        val j = json?.let { runCatching { JSONObject(it) }.getOrNull() }
            ?: return listOf("Ainda não rodou. Abra o OSM (em qualquer tela com texto) e toque UMA vez na bolha; volte aqui.")
        val out = arrayListOf("Resultado: ${j.optString("verdict")}", "Nós lidos: ${j.optInt("nodes")} • com texto: ${j.optInt("withText")} • com id: ${j.optInt("withViewId")} • pacote: ${j.optString("package")}")
        val s = j.optJSONArray("sample")
        if (s != null && s.length() > 0) out.add("Textos expostos (${s.length()} primeiros): " + (0 until s.length()).joinToString(" | ") { s.getJSONObject(it).optString("t") })
        return out
    }
}

@Composable
internal fun ExpTestCard(slot: Int) {
    val ctx = LocalContext.current
    val lines = rememberLoaded<List<String>>(emptyList(), UiBus.version, "exptest$slot") {
        val r = Repo(ctx); val f = r.fieldMap(slot)
        val comp = f[K.COMP_TYPE]?.value; val hum = f[K.RIVAL_HUMAN]?.value
        val now = "Jogo atual: vs ${f[K.RIVAL_TEAM]?.value ?: "rival não lido"} • tipo: ${comp ?: "não lido"} • rival humano: ${hum ?: "não lido"}" +
            (if (comp == "Copa" || comp == "Batalha") " → o teste NÃO se aplica a este jogo ($comp é decisivo)." else if (hum != "Sim") " → o teste só vale contra rival humano (leia o Pré-jogo para o app identificar)." else " → este jogo pode ter teste se as duas melhores táticas empatarem.")
        val w = r.dao.plan(slot, "expwhy")?.json?.let { runCatching { JSONObject(it) }.getOrNull() }
        val last = w?.let { "Última geração de tática (J${it.optInt("round")} vs ${it.optString("rival")}): " + (if (it.optBoolean("explore")) it.optString("why") else "sem teste — " + it.optString("why").ifBlank { "motivo não registrado" }) }
            ?: "Nenhuma tática foi gerada desde esta versão: gere a tática (⚡) e volte aqui para ver por que houve ou não teste."
        listOf(now, last) + StatusText.expTest(r.dao.plan(slot, "exptest")?.json)
    }
    Fold("🧪", "Teste controlado entre duas táticas", if (lines.getOrNull(2)?.startsWith("Nenhum") == true) "nenhum ainda" else "${lines.size - 2} recente(s)") {
        Hint("Contra rival humano, quando as duas melhores táticas empatam no simulador, o app sugere a menos usada para ganhar dado real. Não vale para Copa, Batalha, jogo decisivo nem tática da lista EVITE.", "como funciona")
        for (l in lines) Text("• $l", fontSize = 12.sp, modifier = Modifier.padding(top = 3.dp))
    }
}

@Composable
internal fun ResaleCard(slot: Int) {
    val ctx = LocalContext.current
    val lines = rememberLoaded<List<String>>(emptyList(), UiBus.version, "resale$slot") { val r = Repo(ctx); StatusText.resale(r, slot) + StatusText.trainValue(r) }
    Fold("🔁", "Revenda e treino que valoriza", "status") {
        Hint("O Mercado só mostra o preço pedido; o valor do jogador é ESTIMADO pelo seu elenco. Aqui você vê o que já foi lido e o que falta para sair uma sugestão (a dica 🔁 aparece na bolha e em Hoje quando há jogador abaixo do preço-alvo). Nada gasta Boss Coins.", "como funciona")
        for (l in lines) Text(l, fontSize = 12.sp, modifier = Modifier.padding(top = 3.dp), fontWeight = FontWeight.Normal)
    }
}

@Composable
internal fun A11yCard() {
    val ctx = LocalContext.current
    val lines = StatusText.a11y(Settings.get(ctx, A11yProbe.KEY, "").ifBlank { null })
    Title("Teste: o OSM expõe o texto pela acessibilidade?")
    Hint("Só um teste de curiosidade (nada muda na leitura). Passo único: abra o OSM, toque UMA vez na bolha e volte aqui; o resultado aparece abaixo na próxima vez que abrir Ajustes.", "como fazer")
    for (l in lines) Text(l, fontSize = 12.sp, modifier = Modifier.padding(top = 3.dp))
}
