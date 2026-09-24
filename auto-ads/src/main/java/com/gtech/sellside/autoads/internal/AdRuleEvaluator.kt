package com.gtech.sellside.autoads.internal

import com.gtech.sellside.autoads.AdFormat
import com.gtech.sellside.autoads.AdRule

internal object AdRuleEvaluator {

  sealed class EvaluationResult {
    object Allowed : EvaluationResult()
    data class Denied(
      val reason: String,
      val ruleId: String,
    ) : EvaluationResult()
  }

  fun evaluate(
    rule: AdRule,
    context: AdShowContext,
  ): EvaluationResult {
    return when (rule) {
      is AdRule.Always -> EvaluationResult.Allowed
      is AdRule.Never -> evaluateCondition(false, rule) { "Never" }
      is AdRule.And -> {
        rule.rules.asSequence()
          .map { evaluate(it, context) }
          .firstOrNull { it is EvaluationResult.Denied }
          ?: EvaluationResult.Allowed
      }

      is AdRule.Or -> {
        rule.rules.asSequence()
          .map { evaluate(it, context) }
          .firstOrNull { it is EvaluationResult.Allowed }
          ?: evaluateCondition(false, rule) { "All OR conditions failed" }
      }

      is AdRule.Not -> {
        when (evaluate(rule.rule, context)) {
          is EvaluationResult.Allowed -> evaluateCondition(false, rule) { "Negated" }
          is EvaluationResult.Denied -> EvaluationResult.Allowed
        }
      }

      is AdRule.Unknown -> evaluateCondition(
        false,
        rule
      ) { "AdRule not recognized: ${rule.label}" }

      is AdRule.OpportunitiesBetweenAds -> {
        val total = paceTrait(context, rule.formats) { it.opportunitiesSinceLastAd }
        evaluateCondition(total >= rule.min, rule) {
          "Minimum opportunity threshold not met (Min: ${rule.min}, Actual: $total)"
        }
      }

      is AdRule.ScreensBetweenAds -> {
        val count = paceTrait(context, rule.formats) { it.screensSinceLastAd }
        evaluateCondition(count >= rule.min, rule) {
          "Minimum screen count not met (Min: ${rule.min}, Actual: $count)"
        }
      }

      is AdRule.AppOpensBetweenAds -> {
        val count = paceTrait(context, rule.formats) { it.appOpensSinceLastAd }
        evaluateCondition(count >= rule.min, rule) {
          "Minimum app open count not met (Min: ${rule.min}, Actual: $count)"
        }
      }

      is AdRule.AdsShown -> {
        val total = milestoneTrait(context, rule.formats) { it.adsShown }
        evaluateCondition(checkBounds(total, rule.min, rule.max), rule) {
          "Ads shown not met (Min: ${rule.min}, Max: ${rule.max}, Actual: ${total})"
        }
      }

      is AdRule.TotalAdOpportunities -> {
        val total = milestoneTrait(context, rule.formats) { it.totalOpportunities }
        evaluateCondition(total >= rule.min, rule) {
          "Total Ad Opportunity threshold not met (Min: ${rule.min}, Actual: $total)"
        }
      }

      is AdRule.TotalScreensSeen -> {
        val total = context.totalScreens
        evaluateCondition(total >= rule.min, rule) {
          "Total Screen threshold not met (Min: ${rule.min}, Actual: $total)"
        }
      }

      is AdRule.TotalAppOpens -> {
        val total = context.totalAppOpens
        evaluateCondition(total >= rule.min, rule) {
          "Total App Open threshold not met (Min: ${rule.min}, Actual: $total)"
        }
      }

      is AdRule.TotalRewardsGranted -> {
        val total = milestoneTrait(context, null) { it.totalRewardsGranted }
        evaluateCondition(checkBounds(total, rule.min, rule.max), rule) {
          "Total Rewards Granted not met (Min: ${rule.min}, Max: ${rule.max}, Actual: $total)"
        }
      }

      is AdRule.TotalRewardValue -> {
        val total = milestoneTrait(context, null) { it.totalRewardValue }
        evaluateCondition(checkBounds(total, rule.min, rule.max), rule) {
          "Total Reward Value not met (Min: ${rule.min}, Max: ${rule.max}, Actual: $total)"
        }
      }

      is AdRule.TimeBetweenAds -> {
        // Find the *most recent* ad time (smallest elapsed time) across the formats
        val resolvedScope = resolveScope(context, rule.formats)
        val minElapsedTime = context.stateMap
          .filterKeys { it in resolvedScope }
          .values
          .minOfOrNull { it.timeSinceLastAd } ?: Long.MAX_VALUE
        evaluateCondition(minElapsedTime >= rule.min, rule) {
          "Minimum time between ads threshold not met (Min: ${rule.min}, Actual: $minElapsedTime)"
        }
      }
    }
  }

  private fun evaluateCondition(
    passed: Boolean,
    rule: AdRule,
    failureReason: () -> String,
  ): EvaluationResult {
    if (passed) return EvaluationResult.Allowed
    val ruleId = rule.label
    return EvaluationResult.Denied(
      reason = failureReason(),
      ruleId = ruleId
    )
  }

  private fun resolveScope(context: AdShowContext, scope: Set<AdFormat>?): Set<AdFormat> {
    return scope ?: context.stateMap.keys
  }

  /**
   * For pacing rules (e.g., "since last ad"), we care about the *most recent* ad shown in the scope.
   * This returns the minimum value (e.g., min screens since any ad in scope).
   */
  private fun paceTrait(
    context: AdShowContext,
    scope: Set<AdFormat>?,
    extractor: (AdState) -> Int,
  ): Int {
    val resolvedScope = resolveScope(context, scope)
    return context.stateMap
      .filterKeys { it in resolvedScope }
      .values
      .minOfOrNull(extractor) ?: 0
  }

  /**
   * For additive milestone rules (e.g., "total ads shown"), we sum the counts across the specified scope.
   */
  private fun milestoneTrait(
    context: AdShowContext,
    scope: Set<AdFormat>?,
    extractor: (AdState) -> Int,
  ): Int {
    val resolvedScope = resolveScope(context, scope)
    return context.stateMap
      .filterKeys { it in resolvedScope }
      .values
      .sumOf(extractor)
  }


  private fun checkBounds(value: Int, min: Int?, max: Int?): Boolean {
    val minPass = min?.let { value >= it } ?: true
    val maxPass = max?.let { value <= it } ?: true
    return minPass && maxPass
  }
}