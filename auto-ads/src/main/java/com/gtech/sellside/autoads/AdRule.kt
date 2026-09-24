package com.gtech.sellside.autoads

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.InternalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.SerializationStrategy
import kotlinx.serialization.descriptors.PolymorphicKind
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.buildSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonClassDiscriminator
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.serializer

@OptIn(ExperimentalSerializationApi::class)
@Serializable(with = AdRule.Serializer::class)
@JsonClassDiscriminator("type")
sealed class AdRule {
  abstract val label: String

  /**
   * Logical rule that always evaluates to `true`.
   *
   * @param label A label for this rule, used for debugging and analytics.
   */
  @Serializable
  @SerialName("always")
  data class Always @JvmOverloads constructor(
    @SerialName("label") override val label: String = "Always",
  ) : AdRule()

  /**
   * Logical rule that always evaluates to `false`.
   *
   * @param label A label for this rule, used for debugging and analytics.
   */
  @Serializable
  @SerialName("never")
  data class Never @JvmOverloads constructor(
    @SerialName("label") override val label: String = "Never",
  ) : AdRule()

  /**
   * Logical rule that performs a logical AND operation on a list of rules.
   * Evaluates to `true` if and only if all provided [rules] evaluate to `true`.
   *
   * @param rules The list of rules to be combined with AND.
   * @param label A label for this rule, used for debugging and analytics.
   */
  @Serializable
  @SerialName("and")
  data class And @JvmOverloads constructor(
    @SerialName("rules") val rules: List<AdRule>,
    @SerialName("label") override val label: String = "And",
  ) : AdRule()

  /**
   * Logical rule that performs a logical OR operation on a list of rules.
   * Evaluates to `true` if any of the provided [rules] evaluate to `true`.
   *
   * @param rules The list of rules to be combined with OR.
   * @param label A label for this rule, used for debugging and analytics.
   */
  @Serializable
  @SerialName("or")
  data class Or @JvmOverloads constructor(
    @SerialName("rules") val rules: List<AdRule>,
    @SerialName("label") override val label: String = "Or",
  ) : AdRule()

  /**
   * Logical rule that negates the result of a single [rule].
   *
   * @param rule The rule to be negated.
   * @param label A label for this rule, used for debugging and analytics.
   */
  @Serializable
  @SerialName("not")
  data class Not @JvmOverloads constructor(
    @SerialName("rule") val rule: AdRule,
    @SerialName("label") override val label: String = "Not",
  ) : AdRule()

  /**
   * Pacing rule that waits for a minimum number of "opportunities" since the last ad of any format
   * in the specified scope.
   *
   * **Note:** For Interstitials, an opportunity is a screen transition. For App Opens, it is an
   * app start.
   *
   * @param min The minimum number of opportunities required.
   * @param formats The formats to include in the pacing check. If null, defaults to ALL formats.
   * @param label A label for this rule, used for debugging and analytics.
   */
  @Serializable
  @SerialName("opps_between_ads")
  data class OpportunitiesBetweenAds @JvmOverloads constructor(
    @SerialName("min") val min: Int,
    @SerialName("formats") val formats: Set<AdFormat>? = null,
    @SerialName("label") override val label: String = "OpportunitiesBetweenAds",
  ) : AdRule()

  /**
   * Pacing rule that waits for a minimum number of screens to be seen by the user since the last ad
   * of any formats in the specified scope.
   *
   * @param min The minimum number of screens required since the last ad show.
   * @param formats The formats to include in the pacing check. If null, defaults to ALL formats.
   * @param label A label for this rule.
   */
  @Serializable
  @SerialName("screens_between_ads")
  data class ScreensBetweenAds @JvmOverloads constructor(
    @SerialName("min") val min: Int,
    @SerialName("formats") val formats: Set<AdFormat>? = null,
    @SerialName("label") override val label: String = "ScreensBetweenAds",
  ) : AdRule()

  /**
   * Pacing rule that waits for a minimum number of app opens since the last ad of any format in
   * the specified scope.
   *
   * @param min The minimum number of app starts required since the last ad show.
   * @param formats The formats to include in the pacing check. If null, defaults to ALL formats.
   * @param label A label for this rule.
   */
  @Serializable
  @SerialName("app_opens_between_ads")
  data class AppOpensBetweenAds @JvmOverloads constructor(
    @SerialName("min") val min: Int,
    @SerialName("formats") val formats: Set<AdFormat>? = null,
    @SerialName("label") override val label: String = "AppOpensBetweenAds",
  ) : AdRule()

  /**
   * Pacing rule that limits the number of ads shown based on a maximum (and optional minimum)
   * count within the specified format scope.
   *
   * @param max The maximum number of ads allowed to be shown.
   * @param min The optional minimum number of ads required to have been shown.
   * @param formats The formats to include in the count. If null, defaults to ALL formats.
   * @param label A label for this rule, used for debugging and analytics.
   */
  @Serializable
  @SerialName("ads_shown")
  data class AdsShown @JvmOverloads constructor(
    @SerialName("max") val max: Int,
    @SerialName("min") val min: Int? = null,
    @SerialName("formats") val formats: Set<AdFormat>? = null,
    @SerialName("label") override val label: String = "AdsShown",
  ) : AdRule()

  /**
   * Milestone rule that requires a minimum number of total "opportunities" to have occurred this
   * session.
   *
   * **Note:** Units vary by format (Screens for Interstitials, App Starts for App Open).
   */
  @Serializable
  @SerialName("total_ad_opps")
  data class TotalAdOpportunities @JvmOverloads constructor(
    @SerialName("min") val min: Int,
    @SerialName("formats") val formats: Set<AdFormat>? = null,
    @SerialName("label") override val label: String = "TotalAdOpportunities",
  ) : AdRule()


  /**
   * Milestone rule that requires a minimum number of total session-wide screen transitions
   * to have occurred.
   *
   * @param min The minimum number of total screens required.
   * @param label A label for this rule, used for debugging and analytics.
   */
  @Serializable
  @SerialName("total_screens_seen")
  data class TotalScreensSeen @JvmOverloads constructor(
    @SerialName("min") val min: Int,
    @SerialName("label") override val label: String = "TotalScreensSeen",
  ) : AdRule()


  /**
   * Milestone rule that requires a minimum number of total session-wide app starts to have
   * occurred.
   *
   * @param min The minimum number of total app starts required.
   * @param label A label for this rule, used for debugging and analytics.
   */
  @Serializable
  @SerialName("total_app_opens")
  data class TotalAppOpens @JvmOverloads constructor(
    @SerialName("min") val min: Int,
    @SerialName("label") override val label: String = "TotalAppOpens",
  ) : AdRule()

  /**
   * Pacing rule that waits for a minimum duration of time since the last ad of any format in the
   * specified scope.
   *
   * @param min The minimum duration in milliseconds required since the last ad show.
   * @param formats The formats to include in the pacing check. If null, defaults to ALL formats.
   * @param label A label for this rule, used for debugging and analytics.
   */
  @Serializable
  @SerialName("time_between_ads")
  data class TimeBetweenAds @JvmOverloads constructor(
    @SerialName("min") val min: Long,
    @SerialName("formats") val formats: Set<AdFormat>? = null,
    @SerialName("label") override val label: String = "TimeBetweenAds",
  ) : AdRule()

  /**
   * Milestone rule that requires a minimum number of total rewards granted to have occurred this
   * session.
   *
   * @param min The minimum number of rewards granted required.
   * @param max The maximum number of rewards granted allowed.
   * @param label A label for this rule, used for debugging and analytics.
   */
  @Serializable
  @SerialName("total_rewards_granted")
  data class TotalRewardsGranted @JvmOverloads constructor(
    @SerialName("min") val min: Int? = null,
    @SerialName("max") val max: Int? = null,
    @SerialName("label") override val label: String = "TotalRewardsGranted",
  ) : AdRule()

  /**
   * Milestone rule that requires a minimum total reward value to have been granted this session.
   *
   * @param min The minimum total reward value required.
   * @param max The maximum total reward value allowed.
   * @param label A label for this rule, used for debugging and analytics.
   */
  @Serializable
  @SerialName("total_reward_value")
  data class TotalRewardValue @JvmOverloads constructor(
    @SerialName("min") val min: Int? = null,
    @SerialName("max") val max: Int? = null,
    @SerialName("label") override val label: String = "TotalRewardValue",
  ) : AdRule()

  /**
   * Representation for an unknown or unrecognized rule type.
   *
   * @param rawType The original type string from the JSON.
   * @param label A label for this rule.
   */
  @Serializable
  @SerialName("unknown")
  data class Unknown @JvmOverloads constructor(
    @SerialName("rawType") val rawType: String? = null,
    @SerialName("label") override val label: String = "Unknown",
  ) : AdRule()

  infix fun and(other: AdRule): AdRule {
    val leftRules = if (this is And) this.rules else listOf(this)
    val rightRules = if (other is And) other.rules else listOf(other)
    return And(leftRules + rightRules)
  }

  infix fun or(other: AdRule): AdRule {
    val leftRules = if (this is Or) this.rules else listOf(this)
    val rightRules = if (other is Or) other.rules else listOf(other)
    return Or(leftRules + rightRules)
  }

  operator fun not(): AdRule = if (this is Not) this.rule else Not(this)

  @OptIn(InternalSerializationApi::class, ExperimentalSerializationApi::class)
  object Serializer : KSerializer<AdRule> {

    override val descriptor: SerialDescriptor =
      buildSerialDescriptor("com.gtech.sellside.autoads.AdRule", PolymorphicKind.SEALED)

    internal val knownSerializers: Map<String, KSerializer<out AdRule>> = listOf(
      Always.serializer(),
      Never.serializer(),
      And.serializer(),
      Or.serializer(),
      Not.serializer(),
      OpportunitiesBetweenAds.serializer(),
      ScreensBetweenAds.serializer(),
      AppOpensBetweenAds.serializer(),
      AdsShown.serializer(),
      TotalAdOpportunities.serializer(),
      TotalScreensSeen.serializer(),
      TotalAppOpens.serializer(),
      TimeBetweenAds.serializer(),
      TotalRewardsGranted.serializer(),
      TotalRewardValue.serializer(),
    ).associateBy { it.descriptor.serialName }

    /**
     * Internal marker for strict deserialization mode.
     * When this is present in the [serializersModule], unknown [AdRule] types will trigger
     * a [SerializationException] to allow for configuration-level fallbacks.
     */
    @Serializable
    internal object StrictMode

    override fun deserialize(decoder: Decoder): AdRule {
      val jsonDecoder = decoder as? JsonDecoder
        ?: throw SerializationException("This class can be loaded only by Json")

      val tree = jsonDecoder.decodeJsonElement()
      val type = tree.jsonObject["type"]?.jsonPrimitive?.contentOrNull

      val isStrict = jsonDecoder.serializersModule.getContextual(StrictMode::class) != null
      val targetSerializer = knownSerializers[type] ?: if (isStrict) {
        throw SerializationException("Unknown AdRule type: $type. Triggering fallback.")
      } else {
        return AdRule.Unknown(rawType = type)
      }
      return jsonDecoder.json.decodeFromJsonElement(targetSerializer, tree)
    }

    override fun serialize(encoder: Encoder, value: AdRule) {
      val jsonEncoder = encoder as? JsonEncoder
        ?: throw SerializationException("This class can be saved only by Json")

      // Find the specific serializer for the actual class (e.g., AdRule.Always)
      @Suppress("UNCHECKED_CAST")
      val strategy = value::class.serializer() as SerializationStrategy<AdRule>

      val tree = jsonEncoder.json.encodeToJsonElement(strategy, value)

      // Inject the "type" field into the JSON object
      if (tree is JsonObject) {
        val newContent = tree.toMutableMap()
        // Use the class's @SerialName as the type value
        newContent["type"] = JsonPrimitive(strategy.descriptor.serialName)
        jsonEncoder.encodeJsonElement(JsonObject(newContent))
      } else {
        jsonEncoder.encodeJsonElement(tree)
      }
    }
  }
}