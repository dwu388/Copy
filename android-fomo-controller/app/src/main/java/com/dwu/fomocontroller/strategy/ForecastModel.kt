package com.dwu.fomocontroller.strategy

/** Forecast contract shared by the immutable legacy model and episode model. */
interface ForecastModel {
    val modelId: String
    val trainedThrough: String
    val roiUncertaintyScale: Double
    fun score(trader: String, marketCap: Double, sourceBuyUsd: Double): HybridScore
    fun validateParity(tolerance: Double = 1e-10)
}
