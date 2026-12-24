package ox.flow.csv.codec

/** Fallbacks for basic types: empty strings, zeros and `false`. Opt-in, as they hide that a value was absent.
  *
  * {{{
  * import ox.flow.csv.codec.default.all.given                 // both
  * import ox.flow.csv.codec.default.missingDataFallback.given // missing cells only
  * import ox.flow.csv.codec.default.nullFallback.given        // null cells only
  * }}}
  */
object default:
  object missingDataFallback:
    given MissingDataFallback[String] = MissingDataFallback("")
    given MissingDataFallback[Int] = MissingDataFallback(0)
    given MissingDataFallback[Long] = MissingDataFallback(0L)
    given MissingDataFallback[Double] = MissingDataFallback(0.0)
    given MissingDataFallback[Float] = MissingDataFallback(0.0f)
    given MissingDataFallback[Short] = MissingDataFallback(0: Short)
    given MissingDataFallback[Byte] = MissingDataFallback(0: Byte)
    given MissingDataFallback[Boolean] = MissingDataFallback(false)
    given MissingDataFallback[BigDecimal] = MissingDataFallback(BigDecimal(0))
    given MissingDataFallback[BigInt] = MissingDataFallback(BigInt(0))
  end missingDataFallback

  object nullFallback:
    given NullFallback[String] = NullFallback("")
    given NullFallback[Int] = NullFallback(0)
    given NullFallback[Long] = NullFallback(0L)
    given NullFallback[Double] = NullFallback(0.0)
    given NullFallback[Float] = NullFallback(0.0f)
    given NullFallback[Short] = NullFallback(0: Short)
    given NullFallback[Byte] = NullFallback(0: Byte)
    given NullFallback[Boolean] = NullFallback(false)
    given NullFallback[BigDecimal] = NullFallback(BigDecimal(0))
    given NullFallback[BigInt] = NullFallback(BigInt(0))
  end nullFallback

  object all:
    export missingDataFallback.given
    export nullFallback.given
end default
