package ox.flow.csv

import org.apache.commons.csv.QuoteMode as ApacheQuoteMode

/** Which cells are quoted when writing. Without a quote mode, cells are quoted only when needed (with some differences between formats). */
enum QuoteMode:
  case All, AllNonNull, Minimal, NonNumeric, Never

  private[csv] def toApache: ApacheQuoteMode = this match
    case All        => ApacheQuoteMode.ALL
    case AllNonNull => ApacheQuoteMode.ALL_NON_NULL
    case Minimal    => ApacheQuoteMode.MINIMAL
    case NonNumeric => ApacheQuoteMode.NON_NUMERIC
    case Never      => ApacheQuoteMode.NONE
end QuoteMode

object QuoteMode:
  private[csv] def fromApache(mode: ApacheQuoteMode): QuoteMode = mode match
    case ApacheQuoteMode.ALL          => All
    case ApacheQuoteMode.ALL_NON_NULL => AllNonNull
    case ApacheQuoteMode.MINIMAL      => Minimal
    case ApacheQuoteMode.NON_NUMERIC  => NonNumeric
    case ApacheQuoteMode.NONE         => Never
