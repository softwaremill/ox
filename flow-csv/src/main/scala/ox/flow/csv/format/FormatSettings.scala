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
/** Which [[HeaderMode]] reads the first record.
  *
  * The mode and not the shape it yields, so that a seed says what its dialect does with record zero rather than only what the
  * caller ends up holding: [[HeaderMode.ForceData]] and [[HeaderMode.DropFirstLine]] hand back the same shape and are not the
  * same dialect, and a setting naming the shape could not tell them apart. The shape follows from the mode - each case fixes
  * it - so naming the mode says both.
  */
sealed trait HeaderModeSetting[M <: HeaderMode[?]]
/** When present, the format has a comment marker, so a [[ox.flow.csv.Comment]] can appear among the records. Which character it
  * is lives in the settings - only its presence is in the type. */
sealed trait HasCommentMarker