package com.dwu.fomocontroller.strategy

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.zip.GZIPInputStream
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln1p

/** Evaluates CatBoost's numeric oblivious trees; native categorical CTRs are rejected. */
class EpisodeCatBoostModel private constructor(private val json: JSONObject) : ForecastModel {
    override val modelId = json.getString("modelId")
    override val trainedThrough = json.getString("trainedThrough")
    override val roiUncertaintyScale = json.getDouble("roiUncertaintyScale")
    private val traders = json.getJSONArray("traders").strings().withIndex().associate { it.value to it.index }
    private val reference = json.getJSONArray("confidenceReference").doubles()
    private data class Tree(val features: IntArray, val borders: DoubleArray, val leaves: DoubleArray)
    private class Ensemble(j: JSONObject, private val featureCount: Int) {
        private val scale = j.getDouble("scale")
        private val bias = j.getDouble("bias")
        private val trees = j.getJSONArray("trees").objects().map { tree ->
            val splits = tree.getJSONArray("splits")
            val features = IntArray(splits.length()) { splits.getJSONArray(it).getInt(0) }
            val borders = DoubleArray(splits.length()) { splits.getJSONArray(it).getDouble(1) }
            val leaves = tree.getJSONArray("leaves").doubles()
            require(features.size <= 12 && leaves.size == (1 shl features.size))
            require(features.all { it in 0 until featureCount })
            Tree(features, borders, leaves)
        }
        fun predict(logCap: Double, logUsd: Double, traderIndex: Int?): Double {
            var sum = 0.0
            for (tree in trees) {
                var leaf = 0
                for (depth in tree.features.indices) {
                    val f = tree.features[depth]
                    val value = when (f) {
                        0 -> logCap
                        1 -> logUsd
                        else -> if (traderIndex == f - 2) 1.0 else 0.0
                    }
                    if (value > tree.borders[depth]) leaf = leaf or (1 shl depth)
                }
                sum += tree.leaves[leaf]
            }
            return sum * scale + bias
        }
    }
    private val classifier = Ensemble(json.getJSONObject("classifier"), traders.size + 2)
    private val regressor = Ensemble(json.getJSONObject("regressor"), traders.size + 2)

    override fun score(trader: String, marketCap: Double, sourceBuyUsd: Double): HybridScore {
        require(marketCap.isFinite() && marketCap > 0 && sourceBuyUsd.isFinite() && sourceBuyUsd > 0)
        val index = traders[trader.lowercase(Locale.ROOT)]
        val cap = ln1p(marketCap).toFloat().toDouble() // CatBoost was fitted with float32 features.
        val usd = ln1p(sourceBuyUsd).toFloat().toDouble()
        val raw = classifier.predict(cap, usd, index)
        val p = if (raw >= 0) 1.0 / (1.0 + exp(-raw)) else exp(raw) / (1.0 + exp(raw))
        val roi = regressor.predict(cap, usd, index)
        var low = 0
        var high = reference.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (p < reference[mid]) high = mid else low = mid + 1
        }
        return HybridScore(false, p, roi, low.toDouble() / reference.size)
    }

    override fun validateParity(tolerance: Double) {
        require(modelId.isNotBlank() && roiUncertaintyScale.isFinite() && roiUncertaintyScale >= 0)
        require(reference.isNotEmpty() && reference.all { it.isFinite() && it in 0.0..1.0 })
        require((1 until reference.size).all { reference[it - 1] <= reference[it] })
        for (fixture in json.getJSONArray("fixtures").objects()) {
            val result = score(fixture.getString("trader"), fixture.getDouble("marketCap"),
                fixture.getDouble("sourceBuyUsd"))
            require(abs(result.probabilityProfitableExit - fixture.getDouble("probability")) <= tolerance)
            require(abs(result.predictedRoi - fixture.getDouble("predictedRoi")) <= tolerance)
            require(abs(result.confidenceRank - fixture.getDouble("confidenceRank")) <= tolerance)
        }
    }

    companion object {
        fun fromJsonText(text: String): EpisodeCatBoostModel {
            val json = JSONObject(text)
            require(json.getString("schemaVersion") == "copy_catboost_float_v1")
            require(json.getBoolean("paperOnly") &&
                json.getString("labelContract") == "notification_24h_net_reference_v1") {
                "Only causal 24-hour paper forecasts are supported"
            }
            return EpisodeCatBoostModel(json)
        }
        fun fromGzipBytes(bytes: ByteArray) = fromJsonText(
            GZIPInputStream(bytes.inputStream()).bufferedReader().use { it.readText() })
        private fun JSONArray.strings() = List(length()) { getString(it) }
        private fun JSONArray.doubles() = DoubleArray(length()) { getDouble(it) }
        private fun JSONArray.objects() = List(length()) { getJSONObject(it) }
    }
}
