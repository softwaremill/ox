package ox.flow.csv.format

import ox.flow.csv.format.HeaderMode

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

/** What a parse yields for the first record, as a function of the row type: `[D] =>> D` where the first record is data,
  * `[D] =>> Header` where it is always the header, `[D] =>> D | Header` where it may be either.
  *
  * A lambda rather than an applied type, since the settings are fixed before the row type is known. Applying it is what picks the
  * shape a format parses to, and is where [[HeaderModeSetting]] is headed.
  */
sealed trait HeaderShape[Out[_]]
