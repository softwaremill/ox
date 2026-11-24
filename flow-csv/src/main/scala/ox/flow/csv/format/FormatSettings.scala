package ox.flow.csv.format

import ox.flow.csv.format.HeaderMode

/** When present, truly empty lines (no characters before line separator) are silently dropped. Quoted empty strings (`""`) are preserved.
  *
  * '''Edge case''': for single-column String types, an unquoted empty value is indistinguishable from an empty line and will be dropped —
  * data loss. Use a format without this setting (e.g. RFC4180) if single-column empty strings matter.
  */
sealed trait IgnoreEmptyLines
sealed trait NullString[S <: String]
/** Which [[HeaderMode]] reads the first record. `H` is the mode's class, still awaiting the row type. */
sealed trait HeaderModeSetting[H[t] <: HeaderMode[t,?]]
sealed trait CommentMarker[C <: Char]
/** When present, rows with fewer columns than the target type fail at runtime. When absent, missing trailing fields are handled via
  * [[ox.flow.csv.codec.MissingDataFallback]] which is forced at compile time.
  */
sealed trait DisallowRaggedRows

