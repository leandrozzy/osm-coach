package com.osmaicoach.collector

import org.json.JSONArray
import org.json.JSONObject

/**
 * MODO DE TESTE do seletor de candidatos (ligado só com `lab_on`; nunca troca o plano mostrado): para o confronto atual, compara o plano de
 * referência (o que o app recomenda) com alternativas executáveis com o elenco de agora (mesmo validador, mesmos cenários plausíveis). Guarda,
 * ANTES do início do jogo, o recorte, os critérios, o desempenho estimado no cenário principal e o risco no pior cenário plausível.
 * Escolha voluntária: nada é aplicado sozinho e nenhum "preset" é forçado. O resultado real só entra no aprendizado se a tática JOGADA for confirmada.
 */
object LabCandidates {
    const val KIND = "labcand"

    class Entry(val role: String, val formation: String, val playStyle: String, val main: Double, val worst: Double, val note: String)

    /** Recorte do confronto (separa "fora e inferior" de "fora e superior", alas de passe, A de B). */
    fun recorte(f: Map<String, StoredField>, diff: Int?): String {
        val human = f[K.RIVAL_HUMAN]?.value == "Sim" || f[K.COMP_TYPE]?.value == "Batalha"
        val home = when (f[K.HOME]?.value) { "Casa" -> "Casa"; "Fora" -> "Fora"; else -> "Mando ?" }
        val rel = when { diff == null -> "força ?"; diff >= 4 -> "superior"; diff <= -4 -> "inferior"; else -> "parelho" }
        val rf = f[K.RIVAL_FORMATION]?.value?.takeIf { FieldMerge.known(it) } ?: "formação ?"
        val rs = f[K.RIVAL_PLAN]?.value?.takeIf { FieldMerge.known(it) } ?: "estilo ?"
        return listOf(MatchIdentity.type(f), if (human) "humano" else "CPU", home, rel, rf, rs).joinToString(" • ")
    }

    /** Primeiro teste prioritário: humano, eu fora, rival 4-3-3 B pelas alas. */
    fun firstFocus(f: Map<String, StoredField>): Boolean {
        val rf = f[K.RIVAL_FORMATION]?.value?.let { Formations.canonical(it) } ?: return false
        return f[K.RIVAL_HUMAN]?.value == "Sim" && f[K.HOME]?.value == "Fora" && rf.startsWith("4-3-3") && rf.endsWith("B") && Osm.style(f[K.RIVAL_PLAN]?.value ?: "") == "Jogar pelas alas"
    }

    /**
     * Escolha PURA: referência + (no 1º recorte) as famílias 4-5-1/Remate à vista e 5-3-2/Contra-ataque SE existirem entre os candidatos executáveis
     * + o melhor do simulador + outras famílias distintas. Nada é forçado: a família só aparece se o elenco comporta e o validador aceita.
     */
    fun select(cands: List<Director.Cand>, ref: Pair<String, String>?, focus: Boolean, stats: (Director.Cand) -> Pair<Double, Double>?): List<Entry> {
        fun key(c: Director.Cand) = Formations.base(c.tactic.formation) to (Osm.style(c.tactic.playStyle) ?: c.tactic.playStyle)
        val out = ArrayList<Entry>(); val used = HashSet<Pair<String, String>>()
        fun add(role: String, c: Director.Cand?, note: String) {
            if (c == null || !used.add(key(c))) return
            val st = stats(c) ?: return
            out.add(Entry(role, c.tactic.formation, c.tactic.playStyle, st.first, st.second, note))
        }
        val refC = ref?.let { r -> cands.firstOrNull { key(it) == r } } ?: cands.firstOrNull()
        add("Plano base (referência)", refC, "o que o app recomenda hoje")
        if (focus) {
            add("Família 4-5-1 / Remate à vista", cands.firstOrNull { key(it) == ("4-5-1" to "Remate à vista") }, "só aparece se o meio comporta")
            add("Família 5-3-2 / Contra-ataque", cands.firstOrNull { key(it) == ("5-3-2" to "Contra-ataque") }, "só aparece se defesa e ataque comportam")
        }
        add("Melhor do simulador", cands.firstOrNull(), "maior nota robusta (média + pior caso)")
        for (c in cands) { if (out.size >= 4) break; add("Outra família válida", c, "famílias distintas, mesma regra") }
        return out
    }

    fun toJson(sig: String, recorte: String, focus: Boolean, es: List<Entry>, now: Long): JSONObject = JSONObject().put("sig", sig).put("at", now).put("recorte", recorte).put("focus", focus)
        .put("criteria", "mesmos cenários plausíveis (leitura atual, variação razoável das incertas); média + pior caso; empate técnico mantém o plano base")
        .put("entries", JSONArray(es.map { JSONObject().put("role", it.role).put("formation", it.formation).put("style", it.playStyle).put("main", it.main).put("worst", it.worst).put("note", it.note) }))

    /** Empate técnico: dentro de 0,05 pt/jogo do plano base a recomendação continua o plano base. */
    fun technicalTie(es: List<Entry>): Boolean = es.size < 2 || es.drop(1).none { it.main - es.first().main > 0.05 }

    /** Congela o conjunto ANTES do jogo (uma vez por assinatura; nada depois do início). Só com o modo de teste ligado. */
    suspend fun freeze(repo: Repo, slot: Int, planTactic: Tactic, now: Long = System.currentTimeMillis()): Boolean {
        if (!EngineLab.on(repo)) return false
        val f = repo.fieldMap(slot)
        val at = f[K.MATCH_AT]?.value?.toLongOrNull() ?: return false
        if (at <= now) return false
        val sig = EngineLab.snapshot(f)
        if (repo.dao.plan(slot, KIND)?.json?.let { runCatching { JSONObject(it).optString("sig") }.getOrNull() } == sig) return false
        val inp = Director.tacticInput(repo, slot)
        val rules = TacticEngine.recommend(inp) ?: return false
        val base = Director.simInput(repo, slot)
        val scen = Director.scenarios(repo, slot, base)
        val hist = Director.history(repo, slot)
        val lost = Director.lostAgainst(repo, slot)
        val prior = if (inp.rivalHuman == true) Director.priorFor(repo, slot, rules.diff) else null
        val focus = firstFocus(f)
        val extra = if (focus) listOf("4-5-1", "5-3-2") else emptyList()
        val cands = Director.candidates(rules, inp, scen, hist, lost, prior, extra)
        val es = select(cands, Formations.base(planTactic.formation) to (Osm.style(planTactic.playStyle) ?: planTactic.playStyle), focus) { c -> Director.scenStats(c.tactic, c.rows, scen, hist) }
        if (es.isEmpty()) return false
        repo.dao.putPlan(PlanEntity(slot, KIND, toJson(sig, recorte(f, rules.diff), focus, es, now).toString(), now))
        return true
    }
}
