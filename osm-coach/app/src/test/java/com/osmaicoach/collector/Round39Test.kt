package com.osmaicoach.collector

import org.junit.Assert.*
import org.junit.Test

class Round39Test {
    private val h = 3600_000L
    @Test fun voteMajorityWinsAndTieKeepsCurrent() {
        val now = 1_000_000_000_000L
        val good = now + 11 * h; val bad = now + h
        var l = emptyList<MatchVote.Entry>(); var ch = 0L
        fun add(at: Long, cur: Long?) { val r = MatchVote.add(l, at, cur, now); l = r.first; ch = r.second }
        add(bad, null); assertEquals(bad, ch)            // 1ª leitura é a única
        add(good, bad); assertEquals(bad, ch)            // empate 1×1 mantém o guardado
        add(good + 60_000L, bad); assertEquals(good + 60_000L, ch)   // 2×1 vira
        add(bad, good); assertEquals(good + 60_000L, ch)
    }
    @Test fun passedGameVotesExpire() {
        val now = 1_000_000_000_000L
        val old = MatchVote.add(emptyList(), now - 2 * h, null, now - 3 * h).first
        val r = MatchVote.add(old, now + 20 * h, now - 2 * h, now)
        assertEquals(now + 20 * h, r.second)
    }
}
