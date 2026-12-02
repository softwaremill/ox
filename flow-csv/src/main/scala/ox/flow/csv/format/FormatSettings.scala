package ox.flow.csv.format

import ox.flow.csv.format.HeaderMode
import ox.flow.csv.codec.SurplusDataHandler

/** When present, truly empty lines (no characters before line separator) are silently dropped. Quoted empty strings (`""`) are preserved.
  *
  * '''Edge case''': for single-column String types, an unquoted empty value is indistinguishable from an empty line and will be dropped —
  * data loss. Use a format without this setting (e.g. RFC4180) if single-column empty strings matter.
  */
sealed trait IgnoreEmptyLines
/** When present, the format defines a null string, so a cell can arrive as `null` and every field type needs a
  * [[ox.flow.csv.codec.NullFallback]]. What the string is lives in the settings - only its presence is in the type. */
sealed trait HasNullString
/** Which [[HeaderMode]] reads the first record. `H` is the mode's class, still awaiting the row type. */
sealed trait HeaderModeSetting[H[t] <: HeaderMode[t,?]]
/** When present, the format has a comment marker, so a [[ox.flow.csv.Comment]] can appear among the records. Which character it
  * is lives in the settings - only its presence is in the type. */
sealed trait HasCommentMarker
/** When present, a row may have fewer columns than the target type, and the missing trailing fields are supplied by a
  * [[ox.flow.csv.codec.MissingDataFallback]], which is forced at compile time. When absent, such a row fails at runtime. */
sealed trait HasMissingData

/** When present, a row that cannot be read is decoded to the end and every field that failed is reported, rather than the first.
  *
  * The failures arrive together in [[ox.flow.csv.CsvException.ParserException.DecodingException.RowDecodeException.fieldFailures]],
  * which is what makes the whole row's state visible at once rather than one column per re-run. Costs the work of decoding the
  * fields after the first failure, which is why a format that only needs to know the row is bad leaves this absent. */
sealed trait ValidatedFields


/** Which [[SurplusDataHandler]] answers for a row wider than the target type. `M` is the handler's class, still
  * awaiting the row type - as [[HeaderModeSetting]] carries the header mode's.
  *
  * A wider row is data the target has no room for, and whether to drop it, refuse it, or drop only what carries nothing is a
  * property of the dialect: a writer that pads to the sheet's width leaves trailing empties, and one that does not never will.
  */
sealed trait SurplusModeSetting[M[t] <: SurplusDataHandler[t]]
