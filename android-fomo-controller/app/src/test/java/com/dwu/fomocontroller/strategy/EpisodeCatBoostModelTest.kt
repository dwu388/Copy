package com.dwu.fomocontroller.strategy

import org.junit.Assert.assertEquals
import org.junit.Test
import org.json.JSONArray
import org.json.JSONObject

class EpisodeCatBoostModelTest {
    private fun fixture(): EpisodeCatBoostModel {
        val tree = JSONObject().put("splits", JSONArray().put(JSONArray().put(0).put(10.0)))
            .put("leaves", JSONArray().put(-1.0).put(1.0))
        val ensemble = JSONObject().put("scale", 1).put("bias", 0)
            .put("trees", JSONArray().put(tree))
        val root = JSONObject().put("schemaVersion", "copy_catboost_float_v1")
            .put("modelId", "synthetic").put("trainedThrough", "example")
            .put("paperOnly", true).put("labelContract", "notification_24h_net_reference_v1")
            .put("roiUncertaintyScale", 0.2)
            .put("traders", JSONArray().put("alice"))
            .put("confidenceReference", JSONArray().put(0.1).put(0.5).put(0.9))
            .put("classifier", ensemble).put("regressor", ensemble)
        val probability = 1.0 / (1.0 + kotlin.math.exp(-1.0))
        root.put("fixtures", JSONArray().put(JSONObject().put("trader", "ALICE")
            .put("marketCap", 40_000).put("sourceBuyUsd", 200)
            .put("probability", probability).put("predictedRoi", 1.0)
            .put("confidenceRank", 2.0 / 3.0)))
        return EpisodeCatBoostModel.fromJsonText(root.toString())
    }

    @Test fun numericObliviousTreeAndConfidenceRank() {
        val model = fixture()
        model.validateParity(1e-12)
        assertEquals(-1.0, model.score("unknown", 100.0, 200.0).predictedRoi, 0.0)
    }

    @Test(expected = IllegalArgumentException::class)
    fun invalidInputsFailClosed() = fixture().score("example", 0.0, 100.0).let { Unit }
    @Test fun bundledPrivateModelMatchesPythonFixtures() {
        val asset = checkNotNull(javaClass.classLoader?.getResourceAsStream("episode_catboost.bin"))
            .use { it.readBytes() }
        val model = EpisodeCatBoostModel.fromGzipBytes(asset)
        assertEquals("episode_catboost_24h_v1", model.modelId)
        model.validateParity(1e-10)
    }

    @Test(expected = IllegalArgumentException::class)
    fun promotionWithoutPaperContractFailsClosed() {
        val asset = checkNotNull(javaClass.classLoader?.getResourceAsStream("episode_catboost.bin"))
            .use { it.readBytes() }
        val json = java.util.zip.GZIPInputStream(asset.inputStream()).bufferedReader().use { it.readText() }
        EpisodeCatBoostModel.fromJsonText(JSONObject(json).put("paperOnly", false).toString())
    }

}
