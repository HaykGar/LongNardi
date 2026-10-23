package com.haykg.nardi.ui

import com.haykg.nardi.analyzer.EditTool
import com.haykg.nardi.analyzer.PositionEditor
import org.junit.Assert.assertEquals
import org.junit.Test

class AnalyzerLabelsTest {
    @Test
    fun theEditorPanelNamesTheBanksAndAnyEndgame() {
        val e = PositionEditor().tap(1, 8).tap(1, 9).withTool(EditTool.BLACK).tap(0, 7)
        assertEquals("On board — White 2 · Black 1", AnalyzerLabels.onBoard(e))
        assertEquals("Bank — White 13 · Black 14", AnalyzerLabels.bank(e))
        assertEquals("Endgame — White 13 off · Black 14 off", AnalyzerLabels.endgame(e))
        assertEquals(null, AnalyzerLabels.endgame(PositionEditor().standardStart()))
    }

    @Test
    fun theEvalReadsSignedToThreePlaces() {
        assertEquals("+0.301", AnalyzerLabels.eval(0.3012f))
        assertEquals("-2.000", AnalyzerLabels.eval(-2f))
        assertEquals("—", AnalyzerLabels.eval(null))
    }
}
