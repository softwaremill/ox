package ox.flow.csv

import org.apache.commons.csv.QuoteMode as ApacheQuoteMode

/** Which cells are quoted when writing. Without a quote mode, cells are quoted only when needed (with some differences between formats). */
enum QuoteMode:
  case All, AllNonNull, Minimal

  private[csv] def toApache: ApacheQuoteMode = this match
    case All        => ApacheQuoteMode.ALL
    case AllNonNull => ApacheQuoteMode.ALL_NON_NULL
    case Minimal    => ApacheQuoteMode.MINIMAL
end QuoteMode
